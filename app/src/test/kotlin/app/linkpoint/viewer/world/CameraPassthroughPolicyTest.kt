package app.linkpoint.viewer.world

import android.app.Application
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.CinematicLookSettings
import app.linkpoint.core.scene.StudioBackdropMode
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ui.labelRes
import com.google.android.filament.SwapChainFlags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CameraPassthroughPolicyTest {

    private val context: Application
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun swapChainFlagsRequireBothPassthroughAndHardwareTranslucentSupport() {
        assertEquals(
            SwapChainFlags.CONFIG_TRANSPARENT,
            CameraPassthroughPolicy.resolveSwapChainFlags(
                transparentPassthrough = true,
                translucentBlendSupported = true,
            ),
        )
        assertEquals(
            SwapChainFlags.CONFIG_DEFAULT,
            CameraPassthroughPolicy.resolveSwapChainFlags(
                transparentPassthrough = true,
                translucentBlendSupported = false,
            ),
        )
        assertEquals(
            SwapChainFlags.CONFIG_DEFAULT,
            CameraPassthroughPolicy.resolveSwapChainFlags(
                transparentPassthrough = false,
                translucentBlendSupported = true,
            ),
        )
        assertEquals(
            SwapChainFlags.CONFIG_DEFAULT,
            CameraPassthroughPolicy.resolveSwapChainFlags(
                transparentPassthrough = false,
                translucentBlendSupported = false,
            ),
        )
    }

    @Test
    fun selectingCameraPassthroughAutoIsolatesSelfOnlyWhenNoObjectIsolated() {
        val base = CinematicLookSettings.DEFAULT
        assertFalse(base.isolateSelfOnly)

        val autoIsolated = CameraPassthroughPolicy.resolveBackdropSelection(
            current = base,
            backdrop = StudioBackdropMode.CAMERA_PASSTHROUGH,
            hasExplicitObjectIsolation = false,
        )
        assertEquals(StudioBackdropMode.CAMERA_PASSTHROUGH, autoIsolated.studioBackdrop)
        assertTrue(autoIsolated.isolateSelfOnly)

        val objectIsolated = CameraPassthroughPolicy.resolveBackdropSelection(
            current = base,
            backdrop = StudioBackdropMode.CAMERA_PASSTHROUGH,
            hasExplicitObjectIsolation = true,
        )
        assertEquals(StudioBackdropMode.CAMERA_PASSTHROUGH, objectIsolated.studioBackdrop)
        assertFalse(objectIsolated.isolateSelfOnly)

        val restoredWorld = CameraPassthroughPolicy.resolveBackdropSelection(
            current = autoIsolated,
            backdrop = StudioBackdropMode.WORLD,
            hasExplicitObjectIsolation = false,
        )
        assertEquals(StudioBackdropMode.WORLD, restoredWorld.studioBackdrop)
    }

    @Test
    fun stateTransitionsCoverActivePauseThermalHardwareAndPermissionFallbacks() {
        val active = CameraPassthroughPolicy.resolveState(
            backdrop = StudioBackdropMode.CAMERA_PASSTHROUGH,
            rendererSupportsPassthrough = true,
            hasCameraHardware = true,
            hasCameraPermission = true,
            permissionDenied = false,
            isWorldResumed = true,
            isSevereThermal = false,
            isInPip = false,
            externalDisplayOnlyMode = false,
            lens = CameraPassthroughLens.REAR,
        )
        assertTrue(active.requested)
        assertTrue(active.active)
        assertEquals(CameraPassthroughUnavailableReason.NONE, active.unavailableReason)
        assertFalse(active.shouldRevertBackdrop)

        // ON_PAUSE immediately deactivates CameraX without reverting user's backdrop selection.
        val paused = CameraPassthroughPolicy.resolveState(
            backdrop = StudioBackdropMode.CAMERA_PASSTHROUGH,
            rendererSupportsPassthrough = true,
            hasCameraHardware = true,
            hasCameraPermission = true,
            permissionDenied = false,
            isWorldResumed = false,
            isSevereThermal = false,
            isInPip = false,
            externalDisplayOnlyMode = false,
            lens = CameraPassthroughLens.REAR,
        )
        assertFalse(paused.active)
        assertFalse(paused.shouldRevertBackdrop)

        // Severe thermal escalation unbinds CameraX and surfaces thermal notice.
        val thermal = CameraPassthroughPolicy.resolveState(
            backdrop = StudioBackdropMode.CAMERA_PASSTHROUGH,
            rendererSupportsPassthrough = true,
            hasCameraHardware = true,
            hasCameraPermission = true,
            permissionDenied = false,
            isWorldResumed = true,
            isSevereThermal = true,
            isInPip = false,
            externalDisplayOnlyMode = false,
            lens = CameraPassthroughLens.REAR,
        )
        assertFalse(thermal.active)
        assertEquals(CameraPassthroughUnavailableReason.THERMAL_THROTTLED, thermal.unavailableReason)

        // Software OpenGL ES / unsupported backend reverts backdrop cleanly.
        val unsupported = CameraPassthroughPolicy.resolveState(
            backdrop = StudioBackdropMode.CAMERA_PASSTHROUGH,
            rendererSupportsPassthrough = false,
            hasCameraHardware = true,
            hasCameraPermission = true,
            permissionDenied = false,
            isWorldResumed = true,
            isSevereThermal = false,
            isInPip = false,
            externalDisplayOnlyMode = false,
            lens = CameraPassthroughLens.REAR,
        )
        assertFalse(unsupported.active)
        assertTrue(unsupported.shouldRevertBackdrop)
        assertEquals(CameraPassthroughUnavailableReason.UNSUPPORTED_BACKEND, unsupported.unavailableReason)

        // Missing camera hardware reverts backdrop cleanly.
        val noCamera = CameraPassthroughPolicy.resolveState(
            backdrop = StudioBackdropMode.CAMERA_PASSTHROUGH,
            rendererSupportsPassthrough = true,
            hasCameraHardware = false,
            hasCameraPermission = true,
            permissionDenied = false,
            isWorldResumed = true,
            isSevereThermal = false,
            isInPip = false,
            externalDisplayOnlyMode = false,
            lens = CameraPassthroughLens.REAR,
        )
        assertFalse(noCamera.active)
        assertTrue(noCamera.shouldRevertBackdrop)
        assertEquals(CameraPassthroughUnavailableReason.NO_CAMERA_HARDWARE, noCamera.unavailableReason)

        // Denied permission reverts backdrop cleanly.
        val denied = CameraPassthroughPolicy.resolveState(
            backdrop = StudioBackdropMode.CAMERA_PASSTHROUGH,
            rendererSupportsPassthrough = true,
            hasCameraHardware = true,
            hasCameraPermission = false,
            permissionDenied = true,
            isWorldResumed = true,
            isSevereThermal = false,
            isInPip = false,
            externalDisplayOnlyMode = false,
            lens = CameraPassthroughLens.REAR,
        )
        assertFalse(denied.active)
        assertTrue(denied.shouldRevertBackdrop)
        assertEquals(CameraPassthroughUnavailableReason.PERMISSION_DENIED, denied.unavailableReason)

        // Lens toggle round-trip.
        assertEquals(CameraPassthroughLens.FRONT, CameraPassthroughLens.REAR.toggled())
        assertEquals(CameraPassthroughLens.REAR, CameraPassthroughLens.FRONT.toggled())
    }

    @Test
    fun compositePassthroughBitmapsLayersTransparentOverlayOverCameraFrame() {
        val bg = createBitmap(80, 40, Bitmap.Config.ARGB_8888)
        bg.eraseColor(Color.rgb(20, 140, 220))
        val fg = createBitmap(40, 40, Bitmap.Config.ARGB_8888)
        fg.eraseColor(Color.TRANSPARENT)
        // Draw an opaque red subject patch in the center and a 50% translucent green edge pixel.
        for (y in 15..25) {
            for (x in 15..25) {
                fg.setPixel(x, y, Color.argb(255, 220, 30, 40))
            }
        }
        fg.setPixel(10, 10, Color.argb(128, 0, 255, 0))

        val composited = SnapshotCapture.compositePassthroughBitmaps(bg, fg)
        try {
            assertEquals(40, composited.width)
            assertEquals(40, composited.height)

            // Corner pixel (transparent foreground) must preserve the camera background without black cutout.
            val corner = composited.getPixel(2, 2)
            assertEquals(255, Color.alpha(corner))
            assertEquals(20, Color.red(corner))
            assertEquals(140, Color.green(corner))
            assertEquals(220, Color.blue(corner))

            // Center pixel (opaque foreground) must show the 3D subject cleanly.
            val center = composited.getPixel(20, 20)
            assertEquals(255, Color.alpha(center))
            assertEquals(220, Color.red(center))
            assertEquals(30, Color.green(center))
            assertEquals(40, Color.blue(center))

            // Semi-transparent edge pixel must blend foreground and background cleanly.
            val edge = composited.getPixel(10, 10)
            assertEquals(255, Color.alpha(edge))
            assertTrue("Expected green channel boost from translucent overlay", Color.green(edge) > 180)
            assertTrue("Expected blue channel retained from camera background", Color.blue(edge) > 80)
        } finally {
            bg.recycle()
            fg.recycle()
            composited.recycle()
        }
    }

    @Test
    fun viewportTouchControllerRoutesPassthroughDragPinchAndRecenterTap() {
        val rig = CameraRig()
        var dragCalls = 0
        var pinchCalls = 0
        var recenterTaps = 0
        var fallbackTaps = 0
        val controller = ViewportTouchController(
            cameraRig = rig,
            isCameraPassthroughActive = { true },
            onPassthroughDrag = { _, _, _ -> dragCalls++ },
            onPassthroughPinch = { _ -> pinchCalls++ },
            onPassthroughRecenterTap = { recenterTaps++ },
            onFallbackTap = { _, _, _ -> fallbackTaps++ },
        )
        val view = View(context)

        // Single-finger drag routes to passthrough drag (first move crosses slop, second emits delta).
        val _ = controller.handlePointerDown(0, 100f, 100f, 0L)
        val _ = controller.handlePointersMove(viewHeight = 1000) { id -> if (id == 0) 140f to 115f else null }
        val _ = controller.handlePointersMove(viewHeight = 1000) { id -> if (id == 0) 180f to 130f else null }
        assertTrue("Expected passthrough drag callback", dragCalls > 0)
        controller.handleCancel()

        // Two-finger pinch routes to passthrough pinch.
        val _ = controller.handlePointerDown(0, 100f, 200f, 10L)
        val _ = controller.handlePointerDown(1, 200f, 200f, 12L)
        val _ = controller.handlePointersMove(viewHeight = 1000) { id ->
            when (id) {
                0 -> 60f to 200f
                1 -> 240f to 200f
                else -> null
            }
        }
        assertTrue("Expected passthrough pinch callback", pinchCalls > 0)
        controller.handleCancel()

        // Short tap routes to passthrough recenter instead of world pick.
        controller.dispatchDown(view, 0, 150f, 150f, 100L, MotionEvent.TOOL_TYPE_FINGER, 0)
        val handled = controller.finishPointerUp(view, 0, 152f, 151f, 160L) {}
        assertTrue(handled)
        assertEquals(1, recenterTaps)
        assertEquals(0, fallbackTaps)
    }

    @Test
    fun cameraPassthroughBackdropAndStringsAreLocalizedAcrossLocales() {
        val labelResId = StudioBackdropMode.CAMERA_PASSTHROUGH.labelRes()
        assertEquals(R.string.enum_studio_backdrop_mode_camera_passthrough, labelResId)

        val requiredStringIds = listOf(
            R.string.enum_studio_backdrop_mode_camera_passthrough,
            R.string.world_phototools_passthrough_camera_error,
            R.string.world_phototools_passthrough_hint,
            R.string.world_phototools_passthrough_paused_thermal,
            R.string.world_phototools_passthrough_recenter,
            R.string.world_phototools_passthrough_switch_camera_front,
            R.string.world_phototools_passthrough_switch_camera_rear,
            R.string.world_phototools_passthrough_unavailable_backend,
            R.string.world_phototools_passthrough_unavailable_no_camera,
            R.string.world_phototools_passthrough_unavailable_permission,
        )
        val locales = listOf(
            Locale.ENGLISH,
            Locale.GERMAN,
            Locale.FRENCH,
            Locale.JAPANESE,
            Locale.KOREAN,
            Locale.SIMPLIFIED_CHINESE,
            Locale.forLanguageTag("es"),
            Locale.forLanguageTag("it"),
            Locale.forLanguageTag("pt-BR"),
            Locale.forLanguageTag("ru"),
            Locale.forLanguageTag("ar"),
        )
        val defaultLabel = context.getString(labelResId)
        assertTrue(defaultLabel.isNotBlank())

        for (locale in locales) {
            val cfg = Configuration(context.resources.configuration).apply { setLocale(locale) }
            val localizedCtx = context.createConfigurationContext(cfg)
            for (resId in requiredStringIds) {
                val text = localizedCtx.getString(resId)
                assertTrue("Expected non-blank string for $locale resId=$resId", text.isNotBlank())
            }
            if (locale != Locale.ENGLISH) {
                assertNotEquals(
                    "Expected localized label for $locale",
                    defaultLabel,
                    localizedCtx.getString(labelResId),
                )
            }
        }
    }
}
