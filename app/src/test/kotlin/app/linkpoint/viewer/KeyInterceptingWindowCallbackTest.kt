package app.linkpoint.viewer

import android.view.ActionMode
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.SearchEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyInterceptingWindowCallbackTest {

    @Test
    fun consumedKeyEventShortCircuitsBaseCallback() {
        val base = RecordingWindowCallback(dispatchKeyResult = false)
        val wrapped = wrapKeyInterceptingWindowCallback(base) { true }

        val result = wrapped.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_W))

        assertTrue(result)
        assertEquals(0, base.dispatchedKeys)
    }

    @Test
    fun unconsumedKeyEventDelegatesToBaseCallback() {
        val baseHandled = RecordingWindowCallback(dispatchKeyResult = true)
        val wrappedHandled = wrapKeyInterceptingWindowCallback(baseHandled) { false }
        assertTrue(wrappedHandled.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        assertEquals(1, baseHandled.dispatchedKeys)

        val baseUnhandled = RecordingWindowCallback(dispatchKeyResult = false)
        val wrappedUnhandled = wrapKeyInterceptingWindowCallback(baseUnhandled) { false }
        assertFalse(wrappedUnhandled.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)))
        assertEquals(1, baseUnhandled.dispatchedKeys)
    }

    @Test
    fun consumedGenericMotionEventShortCircuitsBaseCallback() {
        val base = RecordingWindowCallback(dispatchKeyResult = false, dispatchGenericMotionResult = false)
        val wrapped = wrapKeyInterceptingWindowCallback(
            baseCallback = base,
            onGenericMotionEvent = { true },
            onKeyEvent = { false },
        )

        val result = wrapped.dispatchGenericMotionEvent(newTestMotionEvent())

        assertTrue(result)
        assertEquals(0, base.dispatchedGenericMotions)
    }

    @Test
    fun unconsumedGenericMotionEventDelegatesToBaseCallback() {
        val baseHandled = RecordingWindowCallback(dispatchKeyResult = false, dispatchGenericMotionResult = true)
        val wrappedHandled = wrapKeyInterceptingWindowCallback(
            baseCallback = baseHandled,
            onGenericMotionEvent = { false },
            onKeyEvent = { false },
        )
        assertTrue(wrappedHandled.dispatchGenericMotionEvent(newTestMotionEvent()))
        assertEquals(1, baseHandled.dispatchedGenericMotions)

        val baseUnhandled = RecordingWindowCallback(dispatchKeyResult = false, dispatchGenericMotionResult = false)
        val wrappedUnhandled = wrapKeyInterceptingWindowCallback(baseUnhandled) { false }
        assertFalse(wrappedUnhandled.dispatchGenericMotionEvent(newTestMotionEvent()))
        assertEquals(1, baseUnhandled.dispatchedGenericMotions)
    }

    @Test
    fun pointerCaptureAndWindowCallbacksDelegateToBase() {
        val base = RecordingWindowCallback(dispatchKeyResult = false)
        val wrapped = wrapKeyInterceptingWindowCallback(base) { false }

        wrapped.onPointerCaptureChanged(true)
        wrapped.onWindowFocusChanged(true)
        wrapped.onProvideKeyboardShortcuts(mutableListOf(), null, 7)

        assertTrue(base.pointerCaptured)
        assertTrue(base.windowFocused)
        assertEquals(7, base.shortcutsDeviceId)
    }

    private fun newTestMotionEvent(): MotionEvent = MotionEvent::class.java.getDeclaredConstructor().apply { isAccessible = true }.newInstance()

    private class RecordingWindowCallback(
        private val dispatchKeyResult: Boolean,
        private val dispatchGenericMotionResult: Boolean = false,
    ) : Window.Callback {
        var dispatchedKeys = 0
        var dispatchedGenericMotions = 0
        var pointerCaptured = false
        var windowFocused = false
        var shortcutsDeviceId = -1

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            dispatchedKeys++
            return dispatchKeyResult
        }

        override fun onPointerCaptureChanged(hasCapture: Boolean) {
            pointerCaptured = hasCapture
        }

        override fun onProvideKeyboardShortcuts(
            data: MutableList<KeyboardShortcutGroup>?,
            menu: Menu?,
            deviceId: Int,
        ) {
            shortcutsDeviceId = deviceId
        }

        override fun dispatchKeyShortcutEvent(event: KeyEvent): Boolean = false
        override fun dispatchTouchEvent(event: MotionEvent): Boolean = false
        override fun dispatchTrackballEvent(event: MotionEvent): Boolean = false
        override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
            dispatchedGenericMotions++
            return dispatchGenericMotionResult
        }
        override fun dispatchPopulateAccessibilityEvent(event: AccessibilityEvent): Boolean = false
        override fun onCreatePanelView(featureId: Int): View? = null
        override fun onCreatePanelMenu(featureId: Int, menu: Menu): Boolean = false
        override fun onPreparePanel(featureId: Int, view: View?, menu: Menu): Boolean = false
        override fun onMenuOpened(featureId: Int, menu: Menu): Boolean = false
        override fun onMenuItemSelected(featureId: Int, item: MenuItem): Boolean = false
        override fun onWindowAttributesChanged(attrs: WindowManager.LayoutParams) = Unit
        override fun onContentChanged() = Unit
        override fun onWindowFocusChanged(hasFocus: Boolean) {
            windowFocused = hasFocus
        }
        override fun onAttachedToWindow() = Unit
        override fun onDetachedFromWindow() = Unit
        override fun onPanelClosed(featureId: Int, menu: Menu) = Unit
        override fun onSearchRequested(): Boolean = false
        override fun onSearchRequested(searchEvent: SearchEvent?): Boolean = false
        override fun onWindowStartingActionMode(callback: ActionMode.Callback?): ActionMode? = null
        override fun onWindowStartingActionMode(callback: ActionMode.Callback?, type: Int): ActionMode? = null
        override fun onActionModeStarted(mode: ActionMode?) = Unit
        override fun onActionModeFinished(mode: ActionMode?) = Unit
    }
}
