package app.linkpoint.viewer

import android.app.Activity
import android.os.Build
import android.view.WindowManager
import androidx.annotation.RequiresApi
import java.util.function.Consumer

/**
 * Lifecycle-safe, API-guarded bridge for Android 14+ screenshot detection
 * ([Activity.registerScreenCaptureCallback]) and Android 15+ screen recording detection
 * ([WindowManager.addScreenRecordingCallback]).
 *
 * Maintains `minSdk = 29` compatibility via explicit `Build.VERSION.SDK_INT` guards and never
 * applies global `FLAG_SECURE`, allowing creators to record the 3D world while Privacy Shield
 * masks sensitive HUD data.
 */
internal class ScreenCaptureProtectionBridge(
    private val activity: Activity,
    private val onScreenCaptured: () -> Unit,
    private val onScreenRecordingStateChanged: (Boolean) -> Unit,
) {
    private var screenCaptureCallback: Any? = null
    private var screenRecordingConsumer: Consumer<Int>? = null

    fun register() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && screenCaptureCallback == null) {
            screenCaptureCallback = runCatching {
                Api34ScreenCapture.register(activity, onScreenCaptured)
            }.getOrNull()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM && screenRecordingConsumer == null) {
            screenRecordingConsumer = runCatching {
                Api35ScreenRecording.register(activity, onScreenRecordingStateChanged)
            }.getOrNull()
        }
    }

    fun unregister() {
        val captureCb = screenCaptureCallback
        if (captureCb != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            screenCaptureCallback = null
            val _ = runCatching {
                Api34ScreenCapture.unregister(activity, captureCb)
            }
        }
        val recordingConsumer = screenRecordingConsumer
        if (recordingConsumer != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            screenRecordingConsumer = null
            val _ = runCatching {
                Api35ScreenRecording.unregister(activity, recordingConsumer)
            }
            onScreenRecordingStateChanged(false)
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private object Api34ScreenCapture {
        fun register(
            activity: Activity,
            onCaptured: () -> Unit,
        ): Activity.ScreenCaptureCallback {
            val callback = Activity.ScreenCaptureCallback { onCaptured() }
            activity.registerScreenCaptureCallback(activity.mainExecutor, callback)
            return callback
        }

        fun unregister(
            activity: Activity,
            callback: Any,
        ) {
            activity.unregisterScreenCaptureCallback(callback as Activity.ScreenCaptureCallback)
        }
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private object Api35ScreenRecording {
        fun register(
            activity: Activity,
            onRecordingStateChanged: (Boolean) -> Unit,
        ): Consumer<Int>? {
            val windowManager = activity.windowManager ?: return null
            val consumer = Consumer<Int> { state ->
                onRecordingStateChanged(isScreenRecordingVisibleState(state))
            }
            val initialState = windowManager.addScreenRecordingCallback(activity.mainExecutor, consumer)
            onRecordingStateChanged(isScreenRecordingVisibleState(initialState))
            return consumer
        }

        fun unregister(
            activity: Activity,
            consumer: Consumer<Int>,
        ) {
            activity.windowManager?.removeScreenRecordingCallback(consumer)
        }
    }

    companion object {
        const val SCREEN_RECORDING_STATE_NOT_VISIBLE_COMPAT = 0
        const val SCREEN_RECORDING_STATE_VISIBLE_COMPAT = 1

        fun isScreenCaptureDetectionSupported(sdkInt: Int): Boolean = sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        fun isScreenRecordingDetectionSupported(sdkInt: Int): Boolean = sdkInt >= Build.VERSION_CODES.VANILLA_ICE_CREAM

        fun isScreenRecordingVisibleState(state: Int): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            state == WindowManager.SCREEN_RECORDING_STATE_VISIBLE
        } else {
            state == SCREEN_RECORDING_STATE_VISIBLE_COMPAT
        }
    }
}
