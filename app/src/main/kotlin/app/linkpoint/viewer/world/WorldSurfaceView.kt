package app.linkpoint.viewer.world

import android.content.Context
import android.graphics.Rect
import android.os.Bundle
import android.os.Looper
import android.util.AttributeSet
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.SurfaceView
import android.view.View
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeProviderCompat
import app.linkpoint.viewer.R

/**
 * Projected 2D screen node exposed through [WorldSurfaceView]'s [ExploreByTouchHelper]
 * for worn HUD child prim buttons and bounded nearby interactive 3D objects/avatars.
 */
data class VirtualWorldNode(
    val virtualId: Int,
    val boundsInParent: Rect,
    val label: String,
    val roleDescription: String? = null,
    val isHudPrim: Boolean,
    val localId: Long,
    val centerXPx: Float,
    val centerYPx: Float,
    /** Higher priority wins when touch-exploration hover rects overlap (e.g. HUD child button over HUD panel). */
    val hitPriority: Float = 0f,
)

/**
 * Accessible [SurfaceView] hosting the Filament 3D world and worn HUD pass.
 *
 * - Overrides [performClick] and pairs with `WorldRenderer.Touch` so single taps honor
 *   [AccessibilityManager.isTouchExplorationEnabled] without `ClickableViewAccessibility` warnings.
 * - Installs an AndroidX-compatible [ExploreByTouchHelper] via [ViewCompat.setAccessibilityDelegate]
 *   exposing virtual [AccessibilityNodeInfoCompat] nodes for visible worn HUD prims and a bounded
 *   set of nearby interactive 3D objects/avatars.
 * - Observes View and window focus transitions so `WorldInputController` scopes keyboard shortcuts
 *   to 3D viewport focus.
 */
class WorldSurfaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : SurfaceView(context, attrs, defStyleAttr) {

    private val accessibilityManager: AccessibilityManager? =
        context.getSystemService(AccessibilityManager::class.java)

    private var pendingTapX: Float = Float.NaN
    private var pendingTapY: Float = Float.NaN

    /** Invoked by [performClick] with the recorded touch coordinates (or viewport center on assistive click). */
    var onSurfaceTap: ((x: Float, y: Float) -> Boolean)? = null

    /** Invoked when a double-tap gesture completes on the 3D viewport, bypassing single-tap [performClick]. */
    var onSurfaceDoubleTap: ((x: Float, y: Float) -> Boolean)? = null

    /** Invoked whenever this [WorldSurfaceView] gains or loses View focus. */
    var onViewportFocusChanged: ((hasFocus: Boolean) -> Unit)? = null

    /** Invoked whenever focus changes anywhere in the hosting window's View tree. */
    var onWindowFocusStateChanged: ((focusedView: View?) -> Unit)? = null

    /** Invoked on direct pointer down so Compose overlays/chips can release keyboard focus back to the 3D view. */
    var onViewportTouchDown: (() -> Unit)? = null

    /**
     * Invoked for non-TalkBack stylus/eraser hover events (`ACTION_HOVER_ENTER`, throttled
     * `ACTION_HOVER_MOVE` <= 30 Hz, and `ACTION_HOVER_EXIT`).
     */
    var onStylusHover: ((action: Int, x: Float, y: Float) -> Unit)? = null

    /** Invoked when the stylus primary side button is pressed while hovering over the viewport. */
    var onStylusHoverPrimaryButton: ((x: Float, y: Float) -> Unit)? = null

    /** Supplies bounded virtual accessibility nodes for the current `(width, height)` viewport. */
    var virtualNodesProvider: ((width: Int, height: Int) -> List<VirtualWorldNode>)? = null

    /** Handles `ACTION_CLICK` on a virtual node (worn HUD prim touch or 3D object/avatar action sheet). */
    var virtualNodeClickHandler: ((node: VirtualWorldNode, width: Int, height: Int) -> Boolean)? = null

    /** Invoked with throttled physical-mouse hover coordinates when TalkBack Touch Exploration is off. */
    var onMouseHover: ((x: Float, y: Float, width: Int, height: Int) -> Unit)? = null

    /** Invoked when physical-mouse hover exits the viewport or when pointer capture begins. */
    var onMouseHoverExit: (() -> Unit)? = null

    /** Supplies whether an active drag/pinch gesture should suppress mouse hover raycasts. */
    var isPointerGestureActiveProvider: (() -> Boolean)? = null

    /** Invoked with relative `(dx, dy)` mouse deltas while hardware pointer capture is active. */
    var onCapturedPointerDelta: ((dx: Float, dy: Float) -> Unit)? = null

    /** Invoked on primary button press/release while hardware pointer capture is active. */
    var onCapturedPointerPrimaryAction: ((pressed: Boolean) -> Unit)? = null

    /** Invoked on vertical scroll wheel movement while hardware pointer capture is active. */
    var onCapturedPointerScroll: ((vscroll: Float) -> Unit)? = null

    /** Invoked on uncaptured vertical mouse scroll wheel movement over this 3D viewport. */
    var onMouseScroll: ((vscroll: Float) -> Boolean)? = null

    /** Invoked whenever hardware pointer capture is acquired or released on this surface view. */
    var onPointerCaptureStateChanged: ((hasCapture: Boolean) -> Unit)? = null

    private val exploreByTouchHelper = ExploreByTouchHelper(this)
    private val stylusHoverTracker = StylusHoverTracker()
    private val mouseHoverThrottle = MouseHoverThrottle()
    private val capturedPointerProcessor = CapturedPointerEventProcessor()
    private var appliedPointerIconType: Int = PointerIcon.TYPE_ARROW

    @Volatile
    private var isPointerCaptured: Boolean = false

    private val globalFocusListener = ViewTreeObserver.OnGlobalFocusChangeListener { _, newFocus ->
        onWindowFocusStateChanged?.invoke(newFocus)
    }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        contentDescription = context.getString(R.string.world_viewport_3d_cd)
        if (importantForAccessibility == IMPORTANT_FOR_ACCESSIBILITY_AUTO) {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        ViewCompat.setAccessibilityDelegate(this, exploreByTouchHelper)
        setOnCapturedPointerListener { _, event ->
            val actionMasked = event.actionMasked
            val source = event.source
            val isRelativeMouse =
                (source and InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE
            val isTouchpad =
                (source and InputDevice.SOURCE_TOUCHPAD) == InputDevice.SOURCE_TOUCHPAD

            var x = event.x
            var y = event.y
            var pointerId = MotionEvent.INVALID_POINTER_ID

            if (isRelativeMouse && actionMasked == MotionEvent.ACTION_MOVE) {
                sumRelativeMouseDeltas(
                    historySize = event.historySize,
                    historicalX = { i -> event.getHistoricalX(i) },
                    historicalY = { i -> event.getHistoricalY(i) },
                    currentX = event.x,
                    currentY = event.y,
                ) { summedDx, summedDy ->
                    x = summedDx
                    y = summedDy
                }
            } else if (isTouchpad && event.pointerCount > 0) {
                val pointerIndex = when (actionMasked) {
                    MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP ->
                        event.actionIndex.coerceIn(0, event.pointerCount - 1)

                    MotionEvent.ACTION_MOVE -> {
                        val activeId = capturedPointerProcessor.activeTouchpadPointerId
                        val found = if (activeId != MotionEvent.INVALID_POINTER_ID) {
                            event.findPointerIndex(activeId)
                        } else {
                            -1
                        }
                        if (found >= 0) found else 0
                    }

                    else -> 0
                }
                pointerId = event.getPointerId(pointerIndex)
                x = event.getX(pointerIndex)
                y = event.getY(pointerIndex)
            } else if (event.pointerCount > 0) {
                val pointerIndex = when (actionMasked) {
                    MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP ->
                        event.actionIndex.coerceIn(0, event.pointerCount - 1)

                    else -> 0
                }
                pointerId = event.getPointerId(pointerIndex)
            }

            handleCapturedPointerEvent(
                actionMasked = actionMasked,
                x = x,
                y = y,
                buttonState = event.buttonState,
                vscroll = if (actionMasked == MotionEvent.ACTION_SCROLL) {
                    event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                } else {
                    0f
                },
                source = source,
                pointerId = pointerId,
            )
        }
    }

    /** True when TalkBack / Touch Exploration is active on the device. */
    fun isTouchExplorationEnabled(): Boolean = accessibilityManager?.let { it.isEnabled && it.isTouchExplorationEnabled } == true

    /** Record pointer tap coordinates immediately prior to calling [performClick]. */
    fun recordTapPosition(x: Float, y: Float) {
        pendingTapX = x
        pendingTapY = y
    }

    /** Dispatch a completed double-tap at viewport coordinates ([x], [y]). */
    fun dispatchSurfaceDoubleTap(x: Float, y: Float): Boolean = onSurfaceDoubleTap?.invoke(x, y) ?: false

    /** Notify accessibility services that virtual HUD / 3D world nodes may have updated. */
    fun invalidateVirtualNodes() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            exploreByTouchHelper.invalidateRoot()
        } else {
            post { exploreByTouchHelper.invalidateRoot() }
        }
    }

    /** Return the currently accessibility-focused [VirtualWorldNode], or null if none is focused. */
    fun focusedVirtualNode(): VirtualWorldNode? = exploreByTouchHelper.focusedVirtualNode()

    override fun performClick(): Boolean {
        val superHandled = super.performClick()
        val tapX = if (pendingTapX.isNaN()) width * 0.5f else pendingTapX
        val tapY = if (pendingTapY.isNaN()) height * 0.5f else pendingTapY
        pendingTapX = Float.NaN
        pendingTapY = Float.NaN
        val tapHandled = onSurfaceTap?.invoke(tapX, tapY) ?: false
        return superHandled || tapHandled || true
    }

    /** Synchronize Android hardware pointer capture on this viewport view. */
    fun syncPointerCapture(shouldCapture: Boolean) {
        if (shouldCapture) {
            clearMouseHoverState()
            if (isAttachedToWindow && hasWindowFocus() && !hasPointerCapture()) {
                if (!hasFocus()) {
                    val _ = requestFocus()
                }
                requestPointerCapture()
            }
        } else {
            capturedPointerProcessor.reset(onCapturedPointerPrimaryAction)
            if (hasPointerCapture()) {
                releasePointerCapture()
            }
            if (isPointerCaptured) {
                isPointerCaptured = false
                onPointerCaptureStateChanged?.invoke(false)
            }
        }
    }

    /** Update the system desktop cursor icon to hand (interactive hit) or arrow (default). */
    fun applyHoverPointerIcon(interactive: Boolean) {
        val desiredType = if (interactive) PointerIcon.TYPE_HAND else PointerIcon.TYPE_ARROW
        if (appliedPointerIconType == desiredType) return
        appliedPointerIconType = desiredType
        val icon = runCatching { PointerIcon.getSystemIcon(context, desiredType) }.getOrNull()
        if (icon != null) {
            pointerIcon = icon
        }
    }

    /** Clear any active mouse hover throttle, tooltip, and reset cursor icon to default arrow. */
    fun clearMouseHoverState() {
        mouseHoverThrottle.reset()
        applyHoverPointerIcon(interactive = false)
        onMouseHoverExit?.invoke()
    }

    override fun onPointerCaptureChange(hasCapture: Boolean) {
        super.onPointerCaptureChange(hasCapture)
        isPointerCaptured = hasCapture
        capturedPointerProcessor.reset(onCapturedPointerPrimaryAction)
        if (hasCapture) {
            clearMouseHoverState()
        }
        onPointerCaptureStateChanged?.invoke(hasCapture)
    }

    /** Pure JVM-testable handler for captured pointer events delivered while in mouselook. */
    internal fun handleCapturedPointerEvent(
        actionMasked: Int,
        x: Float,
        y: Float,
        buttonState: Int,
        vscroll: Float = 0f,
        source: Int = InputDevice.SOURCE_MOUSE_RELATIVE,
        pointerId: Int = MotionEvent.INVALID_POINTER_ID,
    ): Boolean = capturedPointerProcessor.process(
        source = source,
        actionMasked = actionMasked,
        x = x,
        y = y,
        buttonState = buttonState,
        vscroll = vscroll,
        pointerId = pointerId,
        onDelta = onCapturedPointerDelta,
        onPrimaryAction = onCapturedPointerPrimaryAction,
        onScroll = onCapturedPointerScroll,
    )

    /** Pure JVM-testable handler for non-TalkBack `SOURCE_MOUSE` hover events. */
    internal fun handleMouseHoverEvent(
        actionMasked: Int,
        x: Float,
        y: Float,
        eventTimeMs: Long,
        viewWidth: Int,
        viewHeight: Int,
        captured: Boolean = isPointerCaptured,
        pointerGestureActive: Boolean = isPointerGestureActiveProvider?.invoke() == true,
    ): Boolean = when (actionMasked) {
        MotionEvent.ACTION_HOVER_EXIT -> {
            clearMouseHoverState()
            true
        }

        MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
            if (captured || pointerGestureActive) {
                mouseHoverThrottle.reset()
                false
            } else if (viewWidth <= 0 || viewHeight <= 0) {
                false
            } else {
                if (mouseHoverThrottle.shouldDispatch(x, y, eventTimeMs)) {
                    onMouseHover?.invoke(x, y, viewWidth, viewHeight)
                }
                true
            }
        }

        else -> false
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        if (isTouchExplorationEnabled()) {
            return exploreByTouchHelper.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)
        }
        if (handleStylusHoverEvent(event)) {
            return true
        }
        val isMouse = (event.source and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE
        if (isMouse && handleMouseHoverEvent(event.actionMasked, event.x, event.y, event.eventTime, width, height)) {
            return true
        }
        return super.dispatchHoverEvent(event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (dispatchViewportMouseScroll(
                source = event.source,
                actionMasked = event.actionMasked,
                vscroll = event.getAxisValue(MotionEvent.AXIS_VSCROLL),
                onMouseScroll = onMouseScroll,
            )
        ) {
            return true
        }
        if (!isTouchExplorationEnabled() && event.pointerCount > 0) {
            val toolType = event.getToolType(0)
            when (event.actionMasked) {
                MotionEvent.ACTION_BUTTON_PRESS -> {
                    if (stylusHoverTracker.onGenericButtonPress(toolType, event.actionButton)) {
                        onStylusHoverPrimaryButton?.invoke(event.x, event.y)
                        return true
                    }
                }

                MotionEvent.ACTION_BUTTON_RELEASE -> {
                    stylusHoverTracker.onGenericButtonRelease(toolType, event.actionButton)
                }
            }
        }
        return super.onGenericMotionEvent(event)
    }

    private fun handleStylusHoverEvent(event: MotionEvent): Boolean {
        if (event.pointerCount <= 0) return false
        val toolType = event.getToolType(0)
        if (!StylusHoverTracker.isStylusToolType(toolType)) return false
        val hasListener = onStylusHover != null || onStylusHoverPrimaryButton != null
        val dispatch = stylusHoverTracker.onHoverEvent(
            actionMasked = event.actionMasked,
            toolType = toolType,
            x = event.x,
            y = event.y,
            buttonState = event.buttonState,
            eventTimeMs = event.eventTime,
        )
        if (dispatch != null) {
            onStylusHover?.invoke(dispatch.action, dispatch.x, dispatch.y)
            if (dispatch.primaryButtonPressedEdge) {
                onStylusHoverPrimaryButton?.invoke(dispatch.x, dispatch.y)
            }
        }
        return hasListener
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        exploreByTouchHelper.onHostFocusChanged(gainFocus)
        onViewportFocusChanged?.invoke(gainFocus)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnGlobalFocusChangeListener(globalFocusListener)
    }

    override fun onDetachedFromWindow() {
        stylusHoverTracker.reset()
        syncPointerCapture(false)
        clearMouseHoverState()
        viewTreeObserver.removeOnGlobalFocusChangeListener(globalFocusListener)
        super.onDetachedFromWindow()
    }

    /**
     * AndroidX `ExploreByTouchHelper`-equivalent virtual hierarchy delegate built on
     * `androidx.core` ([AccessibilityDelegateCompat] + [AccessibilityNodeProviderCompat]).
     */
    private class ExploreByTouchHelper(
        private val host: WorldSurfaceView,
    ) : AccessibilityDelegateCompat() {

        private val manager: AccessibilityManager? =
            host.context.getSystemService(AccessibilityManager::class.java)

        private val screenOffset = IntArray(2)
        private val tempScreenRect = Rect()

        private var nodeProvider: NodeProvider? = null
        private var accessibilityFocusedId: Int = INVALID_ID
        private var hoveredVirtualId: Int = INVALID_ID

        private var cachedNodes: List<VirtualWorldNode> = emptyList()
        private var cachedAtMs: Long = 0L
        private var cachedWidth: Int = -1
        private var cachedHeight: Int = -1

        override fun getAccessibilityNodeProvider(host: View): AccessibilityNodeProviderCompat {
            val existing = nodeProvider
            if (existing != null) return existing
            return NodeProvider().also { nodeProvider = it }
        }

        fun invalidateRoot() {
            cachedAtMs = 0L
            sendEventForVirtualView(AccessibilityNodeProviderCompat.HOST_VIEW_ID, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        }

        fun focusedVirtualNode(): VirtualWorldNode? {
            val id = accessibilityFocusedId
            if (id == INVALID_ID) return null
            return currentNodes().firstOrNull { it.virtualId == id }
        }

        fun onHostFocusChanged(gainFocus: Boolean) {
            if (!gainFocus && accessibilityFocusedId != INVALID_ID) {
                clearAccessibilityFocus(accessibilityFocusedId)
            }
        }

        fun dispatchHoverEvent(event: MotionEvent): Boolean {
            val am = manager ?: return false
            if (!am.isEnabled || !am.isTouchExplorationEnabled) return false
            return when (event.actionMasked) {
                MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_HOVER_ENTER -> {
                    val hitId = getVirtualViewAt(event.x, event.y)
                    updateHoveredVirtualView(hitId)
                    hitId != INVALID_ID
                }

                MotionEvent.ACTION_HOVER_EXIT -> {
                    if (hoveredVirtualId != INVALID_ID) {
                        updateHoveredVirtualView(INVALID_ID)
                        true
                    } else {
                        false
                    }
                }

                else -> false
            }
        }

        private fun currentNodes(): List<VirtualWorldNode> {
            val w = host.width
            val h = host.height
            if (w <= 0 || h <= 0) return emptyList()
            val now = System.currentTimeMillis()
            if (w == cachedWidth && h == cachedHeight && now - cachedAtMs < NODE_CACHE_TTL_MS) {
                return cachedNodes
            }
            val fresh = host.virtualNodesProvider?.invoke(w, h).orEmpty()
            cachedNodes = fresh
            cachedWidth = w
            cachedHeight = h
            cachedAtMs = now
            return fresh
        }

        private fun getVirtualViewAt(x: Float, y: Float): Int {
            val ix = x.toInt()
            val iy = y.toInt()
            var best: VirtualWorldNode? = null
            for (n in currentNodes()) {
                if (n.boundsInParent.contains(ix, iy)) {
                    if (best == null || compareHitPriority(n, best) > 0) {
                        best = n
                    }
                }
            }
            return best?.virtualId ?: INVALID_ID
        }

        private fun compareHitPriority(a: VirtualWorldNode, b: VirtualWorldNode): Int {
            if (a.isHudPrim != b.isHudPrim) return if (a.isHudPrim) 1 else -1
            val priCmp = a.hitPriority.compareTo(b.hitPriority)
            if (priCmp != 0) return priCmp
            val areaA = a.boundsInParent.width().toLong() * a.boundsInParent.height().toLong()
            val areaB = b.boundsInParent.width().toLong() * b.boundsInParent.height().toLong()
            return areaB.compareTo(areaA) // Smaller button rect wins over larger container rect
        }

        private fun updateHoveredVirtualView(virtualViewId: Int) {
            if (hoveredVirtualId == virtualViewId) return
            val previousId = hoveredVirtualId
            hoveredVirtualId = virtualViewId
            if (virtualViewId != INVALID_ID) {
                sendEventForVirtualView(virtualViewId, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER)
            }
            if (previousId != INVALID_ID) {
                sendEventForVirtualView(previousId, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
            }
        }

        private fun createNode(virtualViewId: Int): AccessibilityNodeInfoCompat? {
            if (virtualViewId == AccessibilityNodeProviderCompat.HOST_VIEW_ID) {
                val root = AccessibilityNodeInfoCompat.obtain(host)
                super.onInitializeAccessibilityNodeInfo(host, root)
                root.className = SurfaceView::class.java.name
                if (root.contentDescription.isNullOrBlank()) {
                    root.contentDescription = host.context.getString(R.string.world_viewport_3d_cd)
                }
                for (child in currentNodes()) {
                    root.addChild(host, child.virtualId)
                }
                return root
            }

            val target = currentNodes().firstOrNull { it.virtualId == virtualViewId } ?: return null
            val node = AccessibilityNodeInfoCompat.obtain()
            node.isEnabled = true
            node.isFocusable = true
            node.isClickable = true
            node.className = "android.widget.Button"
            node.packageName = host.context.packageName
            node.setSource(host, virtualViewId)
            node.setParent(host)
            node.contentDescription = target.label
            if (!target.roleDescription.isNullOrBlank()) {
                node.roleDescription = target.roleDescription
            }

            @Suppress("DEPRECATION")
            node.setBoundsInParent(target.boundsInParent)
            host.getLocationOnScreen(screenOffset)
            tempScreenRect.set(target.boundsInParent)
            tempScreenRect.offset(screenOffset[0], screenOffset[1])
            node.setBoundsInScreen(tempScreenRect)
            node.isVisibleToUser = true

            val a11yFocused = accessibilityFocusedId == virtualViewId
            node.isAccessibilityFocused = a11yFocused
            node.addAction(
                if (a11yFocused) {
                    AccessibilityNodeInfoCompat.ACTION_CLEAR_ACCESSIBILITY_FOCUS
                } else {
                    AccessibilityNodeInfoCompat.ACTION_ACCESSIBILITY_FOCUS
                },
            )
            node.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK)
            return node
        }

        private fun performNodeAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
            if (virtualViewId == AccessibilityNodeProviderCompat.HOST_VIEW_ID) {
                return host.performAccessibilityAction(action, arguments)
            }
            return when (action) {
                AccessibilityNodeInfoCompat.ACTION_ACCESSIBILITY_FOCUS -> requestAccessibilityFocus(virtualViewId)

                AccessibilityNodeInfoCompat.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> clearAccessibilityFocus(virtualViewId)

                AccessibilityNodeInfoCompat.ACTION_CLICK -> {
                    val target = currentNodes().firstOrNull { it.virtualId == virtualViewId } ?: return false
                    val handled = host.virtualNodeClickHandler?.invoke(target, host.width, host.height) ?: false
                    if (handled) {
                        sendEventForVirtualView(virtualViewId, AccessibilityEvent.TYPE_VIEW_CLICKED)
                    }
                    handled
                }

                else -> false
            }
        }

        private fun requestAccessibilityFocus(virtualViewId: Int): Boolean {
            val am = manager ?: return false
            if (!am.isEnabled) return false
            if (accessibilityFocusedId == virtualViewId) return false
            if (accessibilityFocusedId != INVALID_ID) {
                sendEventForVirtualView(accessibilityFocusedId, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
            }
            accessibilityFocusedId = virtualViewId
            host.invalidate()
            sendEventForVirtualView(virtualViewId, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)
            return true
        }

        private fun clearAccessibilityFocus(virtualViewId: Int): Boolean {
            if (accessibilityFocusedId != virtualViewId) return false
            accessibilityFocusedId = INVALID_ID
            host.invalidate()
            sendEventForVirtualView(virtualViewId, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
            return true
        }

        private fun sendEventForVirtualView(virtualViewId: Int, eventType: Int) {
            if (manager?.isEnabled != true) return
            val parent = host.parent ?: return

            @Suppress("DEPRECATION")
            val event = AccessibilityEvent.obtain(eventType)
            event.isEnabled = true
            event.packageName = host.context.packageName
            if (virtualViewId == AccessibilityNodeProviderCompat.HOST_VIEW_ID) {
                host.onInitializeAccessibilityEvent(event)
            } else {
                val target = currentNodes().firstOrNull { it.virtualId == virtualViewId }
                event.className = "android.widget.Button"
                if (target != null) {
                    event.contentDescription = target.label
                }
                event.setSource(host, virtualViewId)
            }
            parent.requestSendAccessibilityEvent(host, event)
        }

        private inner class NodeProvider : AccessibilityNodeProviderCompat() {
            override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfoCompat? = createNode(virtualViewId)

            override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean = performNodeAction(virtualViewId, action, arguments)

            override fun findFocus(focus: Int): AccessibilityNodeInfoCompat? {
                val id = if (focus == AccessibilityNodeInfoCompat.FOCUS_ACCESSIBILITY) accessibilityFocusedId else INVALID_ID
                return if (id == INVALID_ID) null else createNode(id)
            }
        }
    }

    companion object {
        private const val INVALID_ID = Int.MIN_VALUE

        /** Refresh virtual nodes at ~1.3 Hz max so 15,000-object scenes never stall TalkBack queries. */
        private const val NODE_CACHE_TTL_MS = 750L

        fun hudVirtualId(localId: Long): Int = 0x1000_0000 or (localId.toInt() and 0x0FFF_FFFF)

        fun sceneVirtualId(localId: Long): Int = 0x2000_0000 or (localId.toInt() and 0x0FFF_FFFF)
    }
}

/**
 * Pure-Kotlin helper used by [WorldSurfaceView.onGenericMotionEvent] and JVM unit tests to route
 * uncaptured mouse `ACTION_SCROLL` events over the 3D viewport to [onMouseScroll].
 */
internal fun dispatchViewportMouseScroll(
    source: Int,
    actionMasked: Int,
    vscroll: Float,
    onMouseScroll: ((Float) -> Boolean)?,
): Boolean {
    val isMouse = (source and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE ||
        (source and InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE
    if (!isMouse || actionMasked != MotionEvent.ACTION_SCROLL) return false
    if (!vscroll.isFinite() || vscroll == 0f) return false
    return onMouseScroll?.invoke(vscroll) == true
}
