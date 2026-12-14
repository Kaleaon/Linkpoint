package app.linkpoint.viewer.world.gles

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.view.Surface

/** Typed outcome of an EGL make-current or swap-buffers operation. */
internal enum class GlesEglStatus {
    OK,
    CONTEXT_LOST,
    SURFACE_ERROR,
    NOT_READY,
}

/** Pure-JVM helper classifying EGL call results and distinguishing `EGL_CONTEXT_LOST`. */
internal object GlesEglErrorPolicy {
    const val EGL_SUCCESS: Int = 0x3000
    const val EGL_CONTEXT_LOST: Int = 0x300E

    fun classify(succeeded: Boolean, eglError: Int): GlesEglStatus = when {
        succeeded -> GlesEglStatus.OK
        eglError == EGL_CONTEXT_LOST -> GlesEglStatus.CONTEXT_LOST
        else -> GlesEglStatus.SURFACE_ERROR
    }

    /**
     * Pure-JVM coordinator for attaching a window surface and propagating [GlesEglStatus],
     * detaching the newly created surface if `makeCurrentWindow` fails.
     */
    inline fun attachWindowSurface(
        ensureReady: () -> Boolean,
        detachCurrent: () -> Unit,
        createWindowSurface: () -> GlesEglStatus,
        makeCurrentWindow: () -> GlesEglStatus,
        onAttached: () -> Unit,
    ): GlesEglStatus {
        if (!ensureReady()) return GlesEglStatus.NOT_READY
        detachCurrent()
        val createStatus = createWindowSurface()
        if (createStatus != GlesEglStatus.OK) return createStatus
        val makeCurrentStatus = makeCurrentWindow()
        if (makeCurrentStatus != GlesEglStatus.OK) {
            detachCurrent()
            return makeCurrentStatus
        }
        onAttached()
        return GlesEglStatus.OK
    }
}

/**
 * Pure-JVM helper for selecting the active OpenGL ES feature tier and reporting the
 * user-facing engine badge label.
 */
internal object GlesVersionPolicy {
    const val EGL_OPENGL_ES3_BIT_KHR: Int = 0x0040

    fun engineLabel(majorVersion: Int): String = when {
        majorVersion >= 3 -> "GLES 3.0"
        else -> "GLES 2.0"
    }

    fun supportsGpuSkinning(majorVersion: Int, maxVertexUniformVectors: Int): Boolean = majorVersion >= 3 && maxVertexUniformVectors >= 256
}

/**
 * Manages an [EGL14] display, OpenGL ES 3.0 (with automatic ES 2.0 fallback) context,
 * a persistent 1x1 offscreen pbuffer surface, and the active [Surface] window surface.
 *
 * Keeping a 1x1 pbuffer surface allows Linkpoint to detach the window [EGLSurface] when
 * [WorldSurfaceView] is hidden in the background (e.g., swapping to Chat/IM with background
 * retention enabled) without losing the [EGLContext], shader programs, VBOs, or GPU textures.
 */
internal class GlesContextManager {
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var config: EGLConfig? = null
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var pbufferSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var windowSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    var glMajorVersion: Int = 2
        private set
    val isEs3: Boolean get() = glMajorVersion >= 3
    val engineLabel: String get() = GlesVersionPolicy.engineLabel(glMajorVersion)

    var glVendor: String = "—"
        private set
    var glRenderer: String = "—"
        private set
    var glVersionString: String = "—"
        private set
    var maxTextureSize: Int = 2048
        private set
    var maxVertexUniformVectors: Int = 128
        private set
    var lastError: String? = null
        private set

    val isInitialized: Boolean get() = context != EGL14.EGL_NO_CONTEXT && display != EGL14.EGL_NO_DISPLAY
    val hasWindowSurface: Boolean get() = windowSurface != EGL14.EGL_NO_SURFACE

    val supportsHardwareSkinning: Boolean
        get() = GlesVersionPolicy.supportsGpuSkinning(glMajorVersion, maxVertexUniformVectors)

    /**
     * Initialize EGL display, choose an RGBA8 + Depth24 (fallback Depth16) config, create an
     * OpenGL ES 3.0 context (falling back cleanly to ES 2.0), and bind the persistent 1x1 pbuffer.
     */
    fun initialize(): Boolean {
        if (isInitialized) return true
        lastError = null

        val dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (dpy == EGL14.EGL_NO_DISPLAY) {
            lastError = "eglGetDisplay returned EGL_NO_DISPLAY"
            return false
        }
        val major = IntArray(1)
        val minor = IntArray(1)
        if (!EGL14.eglInitialize(dpy, major, 0, minor, 0)) {
            lastError = "eglInitialize failed (0x${EGL14.eglGetError().toString(16)})"
            return false
        }
        display = dpy

        // Try OpenGL ES 3.0 first, then fall back to OpenGL ES 2.0.
        var chosenConfig = chooseConfig(dpy, preferEs3 = true)
        var ctx = chosenConfig?.let { createContext(dpy, it, clientVersion = 3) } ?: EGL14.EGL_NO_CONTEXT
        var activeMajor = 3
        if (ctx == EGL14.EGL_NO_CONTEXT) {
            chosenConfig = chooseConfig(dpy, preferEs3 = false)
            ctx = chosenConfig?.let { createContext(dpy, it, clientVersion = 2) } ?: EGL14.EGL_NO_CONTEXT
            activeMajor = 2
        }
        if (chosenConfig == null || ctx == EGL14.EGL_NO_CONTEXT) {
            lastError = "Failed to create EGL GLES 3.0 or 2.0 context (0x${EGL14.eglGetError().toString(16)})"
            destroy()
            return false
        }

        val pbufAttribs = intArrayOf(
            EGL14.EGL_WIDTH,
            1,
            EGL14.EGL_HEIGHT,
            1,
            EGL14.EGL_NONE,
        )
        val pbuf = EGL14.eglCreatePbufferSurface(dpy, chosenConfig, pbufAttribs, 0)
        if (pbuf == EGL14.EGL_NO_SURFACE) {
            lastError = "eglCreatePbufferSurface failed (0x${EGL14.eglGetError().toString(16)})"
            EGL14.eglDestroyContext(dpy, ctx)
            destroy()
            return false
        }

        config = chosenConfig
        context = ctx
        pbufferSurface = pbuf
        glMajorVersion = activeMajor

        if (!makeCurrentOffscreen()) {
            lastError = "eglMakeCurrent(pbuffer) failed (0x${EGL14.eglGetError().toString(16)})"
            destroy()
            return false
        }

        queryDriverCaps()
        return true
    }

    /** Attach a [Surface] from [android.view.SurfaceHolder] as the active swap target and return its EGL status. */
    fun attachWindowSurfaceStatus(surface: Surface): GlesEglStatus = GlesEglErrorPolicy.attachWindowSurface(
        ensureReady = { (isInitialized || initialize()) && config != null },
        detachCurrent = ::detachWindowSurface,
        createWindowSurface = {
            val cfg = config
            if (cfg == null) {
                GlesEglStatus.NOT_READY
            } else {
                val surfAttribs = intArrayOf(EGL14.EGL_NONE)
                val win = EGL14.eglCreateWindowSurface(display, cfg, surface, surfAttribs, 0)
                if (win == EGL14.EGL_NO_SURFACE) {
                    val err = EGL14.eglGetError()
                    lastError = "eglCreateWindowSurface failed (0x${err.toString(16)})"
                    GlesEglErrorPolicy.classify(succeeded = false, eglError = err)
                } else {
                    windowSurface = win
                    GlesEglStatus.OK
                }
            }
        },
        makeCurrentWindow = ::makeCurrentWindowStatus,
        onAttached = { EGL14.eglSwapInterval(display, 1) },
    )

    /** Attach a [Surface] from [android.view.SurfaceHolder] as the active swap target. */
    fun attachWindowSurface(surface: Surface): Boolean = attachWindowSurfaceStatus(surface) == GlesEglStatus.OK

    /**
     * Release the window [EGLSurface] while keeping the [EGLContext] alive on the 1x1 pbuffer so
     * GL shaders, meshes, and textures survive tab switches / background retention.
     */
    fun detachWindowSurface() {
        if (display == EGL14.EGL_NO_DISPLAY) return
        if (pbufferSurface != EGL14.EGL_NO_SURFACE && context != EGL14.EGL_NO_CONTEXT) {
            EGL14.eglMakeCurrent(display, pbufferSurface, pbufferSurface, context)
        } else {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        }
        if (windowSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(display, windowSurface)
            windowSurface = EGL14.EGL_NO_SURFACE
        }
    }

    fun makeCurrentWindowStatus(): GlesEglStatus {
        if (!isInitialized || windowSurface == EGL14.EGL_NO_SURFACE) return GlesEglStatus.NOT_READY
        if (EGL14.eglMakeCurrent(display, windowSurface, windowSurface, context)) return GlesEglStatus.OK
        val err = EGL14.eglGetError()
        lastError = "eglMakeCurrent(window) failed (0x${err.toString(16)})"
        return GlesEglErrorPolicy.classify(succeeded = false, eglError = err)
    }

    fun makeCurrentOffscreenStatus(): GlesEglStatus {
        if (!isInitialized || pbufferSurface == EGL14.EGL_NO_SURFACE) return GlesEglStatus.NOT_READY
        if (EGL14.eglMakeCurrent(display, pbufferSurface, pbufferSurface, context)) return GlesEglStatus.OK
        val err = EGL14.eglGetError()
        lastError = "eglMakeCurrent(pbuffer) failed (0x${err.toString(16)})"
        return GlesEglErrorPolicy.classify(succeeded = false, eglError = err)
    }

    fun swapBuffersStatus(): GlesEglStatus {
        if (!isInitialized || windowSurface == EGL14.EGL_NO_SURFACE) return GlesEglStatus.NOT_READY
        if (EGL14.eglSwapBuffers(display, windowSurface)) return GlesEglStatus.OK
        val err = EGL14.eglGetError()
        lastError = "eglSwapBuffers failed (0x${err.toString(16)})"
        return GlesEglErrorPolicy.classify(succeeded = false, eglError = err)
    }

    fun makeCurrentWindow(): Boolean = makeCurrentWindowStatus() == GlesEglStatus.OK

    fun makeCurrentOffscreen(): Boolean = makeCurrentOffscreenStatus() == GlesEglStatus.OK

    fun swapBuffers(): Boolean = swapBuffersStatus() == GlesEglStatus.OK

    fun destroy() {
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (windowSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(display, windowSurface)
                windowSurface = EGL14.EGL_NO_SURFACE
            }
            if (pbufferSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(display, pbufferSurface)
                pbufferSurface = EGL14.EGL_NO_SURFACE
            }
            if (context != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(display, context)
                context = EGL14.EGL_NO_CONTEXT
            }
            EGL14.eglTerminate(display)
            display = EGL14.EGL_NO_DISPLAY
        }
        config = null
    }

    private fun chooseConfig(dpy: EGLDisplay, preferEs3: Boolean): EGLConfig? {
        val renderableType = if (preferEs3) {
            GlesVersionPolicy.EGL_OPENGL_ES3_BIT_KHR
        } else {
            EGL14.EGL_OPENGL_ES2_BIT
        }
        val depthCandidates = intArrayOf(24, 16)
        for (depthBits in depthCandidates) {
            val attribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, depthBits,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RENDERABLE_TYPE, renderableType,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (EGL14.eglChooseConfig(dpy, attribs, 0, configs, 0, 1, numConfigs, 0) &&
                numConfigs[0] > 0 && configs[0] != null
            ) {
                return configs[0]
            }
        }
        return null
    }

    private fun createContext(dpy: EGLDisplay, cfg: EGLConfig, clientVersion: Int): EGLContext {
        val attribs = intArrayOf(
            EGL14.EGL_CONTEXT_CLIENT_VERSION,
            clientVersion,
            EGL14.EGL_NONE,
        )
        return EGL14.eglCreateContext(dpy, cfg, EGL14.EGL_NO_CONTEXT, attribs, 0)
    }

    private fun queryDriverCaps() {
        glVendor = GLES20.glGetString(GLES20.GL_VENDOR)?.trim().orEmpty().ifEmpty { "—" }
        glRenderer = GLES20.glGetString(GLES20.GL_RENDERER)?.trim().orEmpty().ifEmpty { "—" }
        glVersionString = GLES20.glGetString(GLES20.GL_VERSION)?.trim().orEmpty().ifEmpty { "—" }
        // Confirm the driver actually returned OpenGL ES 3.x when ES 3.0 was requested.
        if (glMajorVersion >= 3 && !glVersionString.contains("ES 3", ignoreCase = true)) {
            glMajorVersion = 2
        }
        val tmp = IntArray(1)
        GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, tmp, 0)
        if (tmp[0] > 0) maxTextureSize = tmp[0]
        GLES20.glGetIntegerv(GLES20.GL_MAX_VERTEX_UNIFORM_VECTORS, tmp, 0)
        if (tmp[0] > 0) maxVertexUniformVectors = tmp[0]
    }
}
