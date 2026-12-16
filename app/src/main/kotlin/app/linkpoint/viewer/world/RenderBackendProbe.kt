package app.linkpoint.viewer.world

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.Build
import android.util.Log
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierThresholds
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TextureMemoryTier
import app.linkpoint.core.scene.AnimFetcher
import app.linkpoint.core.scene.LegacyMaterialFetcher
import app.linkpoint.core.scene.MaterialFetcher
import app.linkpoint.core.scene.MeshFetcher
import app.linkpoint.core.scene.PredictiveTexturePreloader
import app.linkpoint.core.scene.SculptFetcher
import app.linkpoint.viewer.MemoryBudgetProfile
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.world.gles.GlesWorldRenderer
import app.linkpoint.viewer.world.shared.DeviceMemoryProfile
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool

/**
 * Structured reason explaining why Filament automatically fell back to OpenGL ES.
 * Formatted into localized user-facing text by Compose UI via [stringResource].
 */
sealed interface RenderFallbackReason {
    data class GlesVersionTooLow(val major: Int, val minor: Int) : RenderFallbackReason
    data class FilamentInitFailed(val detail: String) : RenderFallbackReason
    data class VulkanUnsupported(val major: Int, val minor: Int) : RenderFallbackReason
    data class VulkanInitFailed(val detail: String) : RenderFallbackReason
}

/**
 * Detected Android Vulkan hardware capability metadata queried via [PackageManager]
 * without opening a Vulkan instance or native graphics context.
 */
data class VulkanCapabilityInfo(
    val supported: Boolean = false,
    val versionRaw: Int = 0,
    val major: Int = 0,
    val minor: Int = 0,
    val patch: Int = 0,
    val hardwareLevel: Int = -1,
    val sdkInt: Int = 0,
    val gpuRenderer: String = "",
    val deviceModel: String = "",
    val board: String = "",
) {
    /** Human-readable Vulkan version label (e.g., `Vulkan 1.3.0`, `Vulkan 1.1.0`, or `No Vulkan`). */
    val versionLabel: String
        get() = if (supported && major > 0) "Vulkan $major.$minor.$patch" else "No Vulkan"

    /** True when the device declares Vulkan 1.1 or newer. */
    val isVulkan11OrHigher: Boolean
        get() = supported && (major > 1 || (major == 1 && minor >= 1))
}

/**
 * Live status snapshot of Linkpoint's 3D render engine selection, detected OpenGL ES / Vulkan
 * capability, and whether an automatic fallback occurred.
 */
data class RenderBackendStatus(
    val requestedBackend: RenderEngineBackend = RenderEngineBackend.DEFAULT,
    val activeBackend: RenderEngineBackend = RenderEngineBackend.DEFAULT,
    val detectedGlesMajor: Int = 3,
    val detectedGlesMinor: Int = 0,
    val fallbackOccurred: Boolean = false,
    val fallbackReason: RenderFallbackReason? = null,
    val noticeDismissed: Boolean = false,
    val requestedFilamentApi: FilamentGraphicsApi = FilamentGraphicsApi.DEFAULT,
    val activeFilamentApi: FilamentBackendApi = FilamentBackendApi.OPENGL_ES,
    val vulkanCapability: VulkanCapabilityInfo = VulkanCapabilityInfo(),
) {
    /** Human-readable GPU capability badge (e.g., `OpenGL ES 3.2`, `OpenGL ES 2.0`). */
    val detectedGlesLabel: String
        get() = if (detectedGlesMajor > 0) "OpenGL ES $detectedGlesMajor.$detectedGlesMinor" else "Unknown GLES"

    /** Combined detected GPU capability summary including Vulkan version when supported. */
    val detectedGpuLabel: String
        get() = if (vulkanCapability.supported && vulkanCapability.major > 0) {
            "$detectedGlesLabel · ${vulkanCapability.versionLabel}"
        } else {
            detectedGlesLabel
        }

    /** Human-readable active graphics API label (e.g., `Filament (Vulkan)`, `Filament (OpenGL ES)`). */
    val activeGraphicsApiLabel: String
        get() = when (activeBackend) {
            RenderEngineBackend.FILAMENT -> activeFilamentApi.engineLabel
            RenderEngineBackend.OPENGL_ES -> activeBackend.shortLabel
        }

    /** True when the in-viewport auto-fallback banner should be visible to the user. */
    val showFallbackBanner: Boolean
        get() = fallbackOccurred && !noticeDismissed
}

/**
 * Pure-Kotlin + Android capability probe and guarded renderer factory.
 *
 * Probes the device's declared OpenGL ES and Vulkan capabilities before constructing Filament
 * (`Engine.create`) and wraps Filament initialization in a fail-safe guard so older GPUs,
 * unsupported Vulkan 1.0 drivers, or fatal native initialization errors seamlessly fall back
 * to OpenGL ES instead of crashing the 3D viewport.
 */
object RenderBackendProbe {
    private const val TAG = "RenderBackendProbe"
    private const val FILAMENT_MIN_GLES_MAJOR = 3

    private val gpuProbeLock = Any()

    @Volatile
    private var cachedGpuRenderer: String? = null

    @Volatile
    private var cachedGpuRendererFingerprint: String? = null

    @Volatile
    internal var gpuRendererEglProbeOverrideForTests: (() -> String)? = null

    /** Packed Vulkan 1.1.0 version (`VK_MAKE_VERSION(1, 1, 0)`). */
    const val VULKAN_1_1_VERSION: Int = (1 shl 22) or (1 shl 12)

    /** Minimum Android API level (Android 11 / API 30) for automatic Vulkan backend selection. */
    const val MIN_VULKAN_AUTO_SDK_INT: Int = Build.VERSION_CODES.R

    /**
     * Substrings identifying GPU drivers or software emulators known to exhibit Vulkan swapchain
     * stalls, missing extensions, or stability regressions in Auto mode.
     */
    internal val VULKAN_DRIVER_DENYLIST: List<String> = DeviceTierThresholds.WEAK_OR_SOFTWARE_GPU_TOKENS

    /** Decode Android's `ConfigurationInfo.reqGlEsVersion` packed hex value (e.g. `0x00030002` -> 3.2). */
    fun decodeGlEsVersion(reqGlEsVersion: Int): Pair<Int, Int> {
        if (reqGlEsVersion <= 0) return 0 to 0
        val major = (reqGlEsVersion and 0xFFFF0000.toInt()) ushr 16
        val minor = reqGlEsVersion and 0x0000FFFF
        return major to minor
    }

    /** Decode Vulkan's packed `VK_MAKE_VERSION(major, minor, patch)` integer (e.g. `0x00401000` -> 1.1.0). */
    fun decodeVulkanVersion(versionRaw: Int): Triple<Int, Int, Int> {
        if (versionRaw <= 0) return Triple(0, 0, 0)
        val major = (versionRaw ushr 22) and 0x3FF
        val minor = (versionRaw ushr 12) and 0x3FF
        val patch = versionRaw and 0xFFF
        return Triple(major, minor, patch)
    }

    /** Probe the device's OpenGL ES major/minor version via Android's [ActivityManager] without opening EGL. */
    fun detectDeviceGlEsVersion(context: Context): Pair<Int, Int> = runCatching {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val cfg = am?.deviceConfigurationInfo
        decodeGlEsVersion(cfg?.reqGlEsVersion ?: 0)
    }.getOrDefault(0 to 0)

    /**
     * Probe the device's physical RAM capacity and low-RAM status via Android's [ActivityManager]
     * (`MemoryInfo.totalMem` and `isLowRamDevice`) so renderer and asset cache ceilings respect
     * actual hardware RAM even when `android:largeHeap="true"` is enabled.
     */
    fun detectDeviceMemoryProfile(context: Context): DeviceMemoryProfile = runCatching {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        DeviceMemoryProfile(
            totalPhysicalRamBytes = memInfo.totalMem.coerceAtLeast(0L),
            isLowRamDevice = am?.isLowRamDevice ?: false,
            maxJavaHeapBytes = Runtime.getRuntime().maxMemory(),
        )
    }.getOrDefault(
        DeviceMemoryProfile(
            totalPhysicalRamBytes = 0L,
            isLowRamDevice = false,
            maxJavaHeapBytes = Runtime.getRuntime().maxMemory(),
        ),
    )

    /**
     * Probe Android [ActivityManager] memory signals via [DeviceCapabilityProbe.probeDeviceTier]
     * and derive [TextureMemoryTier.CONSTRAINED] or [TextureMemoryTier.STANDARD].
     *
     * Defaults to [TextureMemoryTier.STANDARD] when [ActivityManager] is unavailable.
     */
    fun detectTextureMemoryTier(context: Context): TextureMemoryTier = runCatching {
        TextureMemoryTier.fromDeviceTier(DeviceCapabilityProbe.probeDeviceTier(context))
    }.getOrDefault(TextureMemoryTier.STANDARD)

    /**
     * Probe the device's Vulkan hardware version and feature level via Android's [PackageManager]
     * without initializing a Vulkan instance, populating [VulkanCapabilityInfo.gpuRenderer] from
     * the cached offscreen EGL `GL_RENDERER` probe.
     *
     * Pass [allowEglProbe] = `false` on latency-sensitive main-thread paths (such as cold startup)
     * to read only cached metadata without creating a temporary EGL context.
     */
    fun detectDeviceVulkanCapability(
        context: Context,
        allowEglProbe: Boolean = true,
        prefs: Prefs? = null,
    ): VulkanCapabilityInfo = runCatching {
        val pm = context.packageManager
        val features = pm.systemAvailableFeatures.orEmpty()
        val versionFeature = features.firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_VERSION }
        val levelFeature = features.firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL }
        val hasVersionFeature = versionFeature != null || pm.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION)
        val versionRaw = when {
            versionFeature != null && versionFeature.version > 0 -> versionFeature.version
            pm.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, VULKAN_1_1_VERSION) -> VULKAN_1_1_VERSION
            hasVersionFeature -> 1 shl 22
            else -> 0
        }
        val (major, minor, patch) = decodeVulkanVersion(versionRaw)
        val hardwareLevel = when {
            levelFeature != null -> levelFeature.version
            pm.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL, 1) -> 1
            pm.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL, 0) -> 0
            else -> -1
        }
        val resolvedPrefs = prefs ?: runCatching { Prefs(context) }.getOrNull()
        val gpuRenderer = resolveGpuRenderer(
            prefs = resolvedPrefs,
            buildFingerprint = Build.FINGERPRINT.orEmpty(),
            allowEglProbe = allowEglProbe,
            eglProbe = gpuRendererEglProbeOverrideForTests ?: ::probeGpuRendererViaEgl,
        )
        VulkanCapabilityInfo(
            supported = hasVersionFeature && major > 0,
            versionRaw = versionRaw,
            major = major,
            minor = minor,
            patch = patch,
            hardwareLevel = hardwareLevel,
            sdkInt = Build.VERSION.SDK_INT,
            gpuRenderer = gpuRenderer,
            deviceModel = Build.MODEL.orEmpty(),
            board = Build.BOARD.orEmpty(),
        )
    }.getOrDefault(VulkanCapabilityInfo(sdkInt = Build.VERSION.SDK_INT))

    /**
     * Thread-safe lookup for the device's `GL_RENDERER` string, checking in-memory cache and
     * [Prefs] (keyed by [buildFingerprint]) before invoking [eglProbe].
     */
    internal fun resolveGpuRenderer(
        prefs: Prefs?,
        buildFingerprint: String = Build.FINGERPRINT.orEmpty(),
        allowEglProbe: Boolean = true,
        eglProbe: () -> String = ::probeGpuRendererViaEgl,
    ): String {
        val normalizedFingerprint = buildFingerprint.trim()
        synchronized(gpuProbeLock) {
            val memRenderer = cachedGpuRenderer
            if (!memRenderer.isNullOrBlank() && cachedGpuRendererFingerprint == normalizedFingerprint) {
                return memRenderer
            }
            val persistedRenderer = runCatching { prefs?.cachedGpuRenderer?.trim().orEmpty() }.getOrDefault("")
            val persistedFingerprint = runCatching { prefs?.cachedGpuRendererFingerprint?.trim().orEmpty() }.getOrDefault("")
            if (persistedRenderer.isNotBlank() && persistedFingerprint == normalizedFingerprint) {
                cachedGpuRenderer = persistedRenderer
                cachedGpuRendererFingerprint = normalizedFingerprint
                return persistedRenderer
            }
            if (!allowEglProbe) {
                return ""
            }
            val probed = runCatching { eglProbe().trim() }.getOrDefault("")
            if (probed.isNotBlank()) {
                cachedGpuRenderer = probed
                cachedGpuRendererFingerprint = normalizedFingerprint
                try {
                    prefs?.let {
                        it.cachedGpuRenderer = probed
                        it.cachedGpuRendererFingerprint = normalizedFingerprint
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "Failed to persist cached GPU renderer", t)
                }
            }
            return probed
        }
    }

    internal fun resetGpuRendererCacheForTests() {
        synchronized(gpuProbeLock) {
            cachedGpuRenderer = null
            cachedGpuRendererFingerprint = null
            gpuRendererEglProbeOverrideForTests = null
        }
    }

    /**
     * Query `GLES20.GL_RENDERER` via a temporary 1x1 offscreen `EGL14` pbuffer and ES 2.0 context.
     *
     * If the calling thread already holds a current EGL context, reads `GL_RENDERER` directly
     * without altering that context. Never terminates `EGL_DEFAULT_DISPLAY`.
     */
    private fun probeGpuRendererViaEgl(): String = runCatching {
        val existingContext = EGL14.eglGetCurrentContext()
        if (existingContext != null && existingContext != EGL14.EGL_NO_CONTEXT) {
            return@runCatching GLES20.glGetString(GLES20.GL_RENDERER)?.trim().orEmpty()
        }

        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display == null || display == EGL14.EGL_NO_DISPLAY) return@runCatching ""

        val major = IntArray(1)
        val minor = IntArray(1)
        if (!EGL14.eglInitialize(display, major, 0, minor, 0)) {
            return@runCatching ""
        }

        var context: EGLContext = EGL14.EGL_NO_CONTEXT
        var surface: EGLSurface = EGL14.EGL_NO_SURFACE
        try {
            val configAttribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE,
                EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE,
                EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE,
                8,
                EGL14.EGL_GREEN_SIZE,
                8,
                EGL14.EGL_BLUE_SIZE,
                8,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            val choseConfig = EGL14.eglChooseConfig(
                display,
                configAttribs,
                0,
                configs,
                0,
                configs.size,
                numConfigs,
                0,
            )
            val config = if (choseConfig && numConfigs[0] > 0) configs[0] else null
            if (config == null) return@runCatching ""

            val pbufferAttribs = intArrayOf(
                EGL14.EGL_WIDTH,
                1,
                EGL14.EGL_HEIGHT,
                1,
                EGL14.EGL_NONE,
            )
            surface = EGL14.eglCreatePbufferSurface(display, config, pbufferAttribs, 0)
                ?: EGL14.EGL_NO_SURFACE
            if (surface == EGL14.EGL_NO_SURFACE) return@runCatching ""

            val contextAttribs = intArrayOf(
                EGL14.EGL_CONTEXT_CLIENT_VERSION,
                2,
                EGL14.EGL_NONE,
            )
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, contextAttribs, 0)
                ?: EGL14.EGL_NO_CONTEXT
            if (context == EGL14.EGL_NO_CONTEXT) return@runCatching ""

            if (!EGL14.eglMakeCurrent(display, surface, surface, context)) {
                return@runCatching ""
            }

            GLES20.glGetString(GLES20.GL_RENDERER)?.trim().orEmpty()
        } finally {
            val unbound = EGL14.eglMakeCurrent(
                display,
                EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_CONTEXT,
            )
            if (!unbound) {
                Log.w(TAG, "Failed to unbind temporary EGL probe context")
            }
            if (surface != EGL14.EGL_NO_SURFACE) {
                val destroyedSurface = EGL14.eglDestroySurface(display, surface)
                if (!destroyedSurface) {
                    Log.w(TAG, "Failed to destroy temporary EGL probe pbuffer surface")
                }
            }
            if (context != EGL14.EGL_NO_CONTEXT) {
                val destroyedContext = EGL14.eglDestroyContext(display, context)
                if (!destroyedContext) {
                    Log.w(TAG, "Failed to destroy temporary EGL probe context")
                }
            }
            val releasedThread = EGL14.eglReleaseThread()
            if (!releasedThread) {
                Log.w(TAG, "Failed to release temporary EGL probe thread state")
            }
        }
    }.getOrDefault("")

    /**
     * Returns true when [capability] matches a known denylisted Vulkan GPU driver, SoC board,
     * or software emulator where Auto mode should remain on OpenGL ES.
     */
    fun isVulkanDriverDenylisted(capability: VulkanCapabilityInfo): Boolean {
        val haystack = listOf(capability.gpuRenderer, capability.deviceModel, capability.board)
            .joinToString(" ")
            .lowercase()
        if (haystack.isBlank()) return false
        return VULKAN_DRIVER_DENYLIST.any { token -> haystack.contains(token) }
    }

    /**
     * Pure-Kotlin pre-flight decision for whether [requested] can proceed directly or must fall
     * back to [RenderEngineBackend.OPENGL_ES] before touching native Filament APIs, and which
     * native Filament graphics API ([FilamentBackendApi.VULKAN] vs [FilamentBackendApi.OPENGL_ES])
     * should be used.
     */
    fun evaluatePreFlight(
        requested: RenderEngineBackend,
        glesMajor: Int,
        glesMinor: Int,
        filamentApiPreference: FilamentGraphicsApi = FilamentGraphicsApi.DEFAULT,
        vulkanCapability: VulkanCapabilityInfo = VulkanCapabilityInfo(),
        filamentInitError: Throwable? = FilamentRuntimeState.initError,
    ): RenderBackendStatus {
        if (requested == RenderEngineBackend.FILAMENT && filamentInitError != null) {
            return buildInitFailureFallback(
                requested = requested,
                glesMajor = glesMajor,
                glesMinor = glesMinor,
                error = filamentInitError,
                filamentApiPreference = filamentApiPreference,
                vulkanCapability = vulkanCapability,
            )
        }
        if (requested == RenderEngineBackend.FILAMENT && glesMajor in 1 until FILAMENT_MIN_GLES_MAJOR) {
            return RenderBackendStatus(
                requestedBackend = requested,
                activeBackend = RenderEngineBackend.OPENGL_ES,
                detectedGlesMajor = glesMajor,
                detectedGlesMinor = glesMinor,
                fallbackOccurred = true,
                fallbackReason = RenderFallbackReason.GlesVersionTooLow(glesMajor, glesMinor),
                noticeDismissed = false,
                requestedFilamentApi = filamentApiPreference,
                activeFilamentApi = FilamentBackendApi.OPENGL_ES,
                vulkanCapability = vulkanCapability,
            )
        }
        if (requested != RenderEngineBackend.FILAMENT) {
            return RenderBackendStatus(
                requestedBackend = requested,
                activeBackend = requested,
                detectedGlesMajor = glesMajor,
                detectedGlesMinor = glesMinor,
                fallbackOccurred = false,
                fallbackReason = null,
                noticeDismissed = false,
                requestedFilamentApi = filamentApiPreference,
                activeFilamentApi = FilamentBackendApi.OPENGL_ES,
                vulkanCapability = vulkanCapability,
            )
        }

        val vulkanHardwareEligible = vulkanCapability.isVulkan11OrHigher && vulkanCapability.hardwareLevel >= 0
        return when (filamentApiPreference) {
            FilamentGraphicsApi.OPENGL_ES -> RenderBackendStatus(
                requestedBackend = requested,
                activeBackend = RenderEngineBackend.FILAMENT,
                detectedGlesMajor = glesMajor,
                detectedGlesMinor = glesMinor,
                fallbackOccurred = false,
                fallbackReason = null,
                noticeDismissed = false,
                requestedFilamentApi = filamentApiPreference,
                activeFilamentApi = FilamentBackendApi.OPENGL_ES,
                vulkanCapability = vulkanCapability,
            )

            FilamentGraphicsApi.AUTO -> {
                val useVulkan = vulkanHardwareEligible &&
                    vulkanCapability.sdkInt >= MIN_VULKAN_AUTO_SDK_INT &&
                    !isVulkanDriverDenylisted(vulkanCapability)
                RenderBackendStatus(
                    requestedBackend = requested,
                    activeBackend = RenderEngineBackend.FILAMENT,
                    detectedGlesMajor = glesMajor,
                    detectedGlesMinor = glesMinor,
                    fallbackOccurred = false,
                    fallbackReason = null,
                    noticeDismissed = false,
                    requestedFilamentApi = filamentApiPreference,
                    activeFilamentApi = if (useVulkan) FilamentBackendApi.VULKAN else FilamentBackendApi.OPENGL_ES,
                    vulkanCapability = vulkanCapability,
                )
            }

            FilamentGraphicsApi.VULKAN -> {
                if (vulkanHardwareEligible) {
                    RenderBackendStatus(
                        requestedBackend = requested,
                        activeBackend = RenderEngineBackend.FILAMENT,
                        detectedGlesMajor = glesMajor,
                        detectedGlesMinor = glesMinor,
                        fallbackOccurred = false,
                        fallbackReason = null,
                        noticeDismissed = false,
                        requestedFilamentApi = filamentApiPreference,
                        activeFilamentApi = FilamentBackendApi.VULKAN,
                        vulkanCapability = vulkanCapability,
                    )
                } else {
                    RenderBackendStatus(
                        requestedBackend = requested,
                        activeBackend = RenderEngineBackend.FILAMENT,
                        detectedGlesMajor = glesMajor,
                        detectedGlesMinor = glesMinor,
                        fallbackOccurred = true,
                        fallbackReason = RenderFallbackReason.VulkanUnsupported(
                            major = vulkanCapability.major,
                            minor = vulkanCapability.minor,
                        ),
                        noticeDismissed = false,
                        requestedFilamentApi = filamentApiPreference,
                        activeFilamentApi = FilamentBackendApi.OPENGL_ES,
                        vulkanCapability = vulkanCapability,
                    )
                }
            }
        }
    }

    /** Build a fallback status after a runtime Filament initialization failure. */
    fun buildInitFailureFallback(
        requested: RenderEngineBackend,
        glesMajor: Int,
        glesMinor: Int,
        error: Throwable,
        filamentApiPreference: FilamentGraphicsApi = FilamentGraphicsApi.DEFAULT,
        vulkanCapability: VulkanCapabilityInfo = VulkanCapabilityInfo(),
    ): RenderBackendStatus {
        val detail = error.message?.trim()?.takeIf { it.isNotEmpty() }?.take(120)
            ?: error::class.java.simpleName
        return RenderBackendStatus(
            requestedBackend = requested,
            activeBackend = RenderEngineBackend.OPENGL_ES,
            detectedGlesMajor = glesMajor,
            detectedGlesMinor = glesMinor,
            fallbackOccurred = true,
            fallbackReason = RenderFallbackReason.FilamentInitFailed(detail),
            noticeDismissed = false,
            requestedFilamentApi = filamentApiPreference,
            activeFilamentApi = FilamentBackendApi.OPENGL_ES,
            vulkanCapability = vulkanCapability,
        )
    }

    /** Build a fallback status after Filament Vulkan initialization fails and recovers on OpenGL ES. */
    fun buildVulkanInitFailureFallback(
        requested: RenderEngineBackend,
        glesMajor: Int,
        glesMinor: Int,
        reason: RenderFallbackReason,
        filamentApiPreference: FilamentGraphicsApi = FilamentGraphicsApi.DEFAULT,
        vulkanCapability: VulkanCapabilityInfo = VulkanCapabilityInfo(),
    ): RenderBackendStatus = RenderBackendStatus(
        requestedBackend = requested,
        activeBackend = RenderEngineBackend.FILAMENT,
        detectedGlesMajor = glesMajor,
        detectedGlesMinor = glesMinor,
        fallbackOccurred = true,
        fallbackReason = reason,
        noticeDismissed = false,
        requestedFilamentApi = filamentApiPreference,
        activeFilamentApi = FilamentBackendApi.OPENGL_ES,
        vulkanCapability = vulkanCapability,
    )

    /** Encode a crash-recovery marker for an in-flight Filament attempt. */
    fun encodeRenderAttemptMarker(apiPreference: FilamentGraphicsApi): String = "${RenderEngineBackend.FILAMENT.key}:${apiPreference.key}"

    /**
     * Decide whether a leftover render-attempt [marker] from a previous process
     * means that attempt died before an engine was ready (native crash / process
     * death) and the persisted backend must auto-revert to Lumiya GLES instead of
     * retrying the same Filament configuration on every launch. Returns a short
     * human-readable detail for the fallback notice, or null when no recovery is
     * needed (no marker, malformed marker, or the user already switched to GLES).
     */
    fun interruptedRenderAttemptDetail(
        marker: String?,
        persistedBackend: RenderEngineBackend,
    ): String? {
        val parts = marker?.trim()?.split(":") ?: return null
        if (parts.size != 2) return null
        if (RenderEngineBackend.byKey(parts[0]) != RenderEngineBackend.FILAMENT) return null
        if (persistedBackend != RenderEngineBackend.FILAMENT) return null
        val api = FilamentGraphicsApi.byKey(parts[1])
        return "previous Filament (${api.shortLabel}) start did not finish"
    }

    /**
     * Merge an [incoming] renderer status reported by `WorldScreen` into [current].
     *
     * When [current] holds an active fallback to [RenderEngineBackend.OPENGL_ES] (for example,
     * after crash recovery reverted a persisted Filament preference to Lumiya GLES), a subsequent
     * non-fallback `OPENGL_ES` status from `WorldScreen` startup must preserve the fallback notice
     * and dismissal state while still refreshing detected GLES/Vulkan capability metadata.
     */
    fun mergeRenderBackendStatus(
        current: RenderBackendStatus,
        incoming: RenderBackendStatus,
    ): RenderBackendStatus {
        if (current.fallbackOccurred &&
            !incoming.fallbackOccurred &&
            current.activeBackend == incoming.activeBackend &&
            current.activeBackend == RenderEngineBackend.OPENGL_ES
        ) {
            val nextCapability =
                if (incoming.vulkanCapability.gpuRenderer.isNotBlank() ||
                    current.vulkanCapability.gpuRenderer.isBlank()
                ) {
                    incoming.vulkanCapability
                } else {
                    current.vulkanCapability
                }
            return current.copy(
                detectedGlesMajor = if (incoming.detectedGlesMajor > 0) incoming.detectedGlesMajor else current.detectedGlesMajor,
                detectedGlesMinor = if (incoming.detectedGlesMajor > 0) incoming.detectedGlesMinor else current.detectedGlesMinor,
                vulkanCapability = nextCapability,
            )
        }
        return incoming
    }

    /**
     * Merge the result of an asynchronous GPU/Vulkan capability probe into [current].
     *
     * When [current] already records an active fallback (`fallbackOccurred == true`), preserve
     * the fallback reason, requested/active backend, and notice dismissal state even when the
     * initial status had a cold/blank GPU renderer cache, updating only the detected capability
     * metadata.
     */
    fun mergeAsyncCapabilityRefresh(
        current: RenderBackendStatus,
        requestedBackend: RenderEngineBackend,
        filamentApiPreference: FilamentGraphicsApi,
        glesMajor: Int,
        glesMinor: Int,
        vulkanCapability: VulkanCapabilityInfo,
    ): RenderBackendStatus {
        val sameGles = glesMajor <= 0 ||
            (current.detectedGlesMajor == glesMajor && current.detectedGlesMinor == glesMinor)
        if (current.vulkanCapability == vulkanCapability && sameGles) {
            return current
        }
        if (current.fallbackOccurred) {
            return current.copy(
                detectedGlesMajor = if (glesMajor > 0) glesMajor else current.detectedGlesMajor,
                detectedGlesMinor = if (glesMajor > 0) glesMinor else current.detectedGlesMinor,
                vulkanCapability = vulkanCapability,
            )
        }
        return evaluatePreFlight(
            requested = requestedBackend,
            glesMajor = glesMajor,
            glesMinor = glesMinor,
            filamentApiPreference = filamentApiPreference,
            vulkanCapability = vulkanCapability,
        ).copy(noticeDismissed = current.noticeDismissed)
    }

    /**
     * Construct the requested [WorldRenderEngine] with automatic Vulkan -> OpenGL ES and
     * Filament -> OpenGL ES fallback, returning both the active engine instance and the
     * resolved [RenderBackendStatus].
     */
    fun createEngineWithFallback(
        requested: RenderEngineBackend,
        context: Context,
        session: ViewerSession,
        meshes: MeshFetcher,
        textureFetcher: TextureFetcher,
        sculpts: SculptFetcher,
        materialFetcher: MaterialFetcher,
        animFetcher: AnimFetcher?,
        predictivePreloader: PredictiveTexturePreloader,
        sharedResourcePool: SharedRenderResourcePool = SharedRenderResourcePool(),
        legacyMaterialFetcher: LegacyMaterialFetcher? = null,
        preloadedCorePayloads: Map<String, PreparedMaterialPayload>? = null,
        deferOptionalMaterials: Boolean = preloadedCorePayloads != null,
        filamentApiPreference: FilamentGraphicsApi = FilamentGraphicsApi.DEFAULT,
        memoryBudgetProfile: app.linkpoint.viewer.MemoryBudgetProfile = app.linkpoint.viewer.MemoryBudgetProfile.forAndroidContext(context),
        deviceTier: DeviceTier = DeviceTier.STANDARD,
        detectedGlesMajor: Int? = null,
        detectedGlesMinor: Int? = null,
        detectedVulkanCapability: VulkanCapabilityInfo? = null,
    ): Pair<WorldRenderEngine, RenderBackendStatus> {
        val (major, minor) = if (detectedGlesMajor != null && detectedGlesMinor != null) {
            detectedGlesMajor to detectedGlesMinor
        } else {
            detectDeviceGlEsVersion(context)
        }
        val vulkanCapability = detectedVulkanCapability ?: detectDeviceVulkanCapability(context)
        val preFlight = evaluatePreFlight(
            requested = requested,
            glesMajor = major,
            glesMinor = minor,
            filamentApiPreference = filamentApiPreference,
            vulkanCapability = vulkanCapability,
        )
        if (preFlight.activeBackend == RenderEngineBackend.OPENGL_ES) {
            if (preFlight.fallbackOccurred) {
                Log.w(TAG, "Pre-flight Filament fallback: ${preFlight.fallbackReason}")
            }
            val gles = GlesWorldRenderer(
                context = context,
                session = session,
                meshes = meshes,
                textureFetcher = textureFetcher,
                sculpts = sculpts,
                materialFetcher = materialFetcher,
                animFetcher = animFetcher,
                predictivePreloader = predictivePreloader,
                sharedPool = sharedResourcePool,
                legacyMaterialFetcher = legacyMaterialFetcher,
                memoryBudgetProfile = memoryBudgetProfile,
                deviceTier = deviceTier,
            )
            return gles to preFlight
        }
        return try {
            val filament = WorldRenderer(
                context = context,
                session = session,
                meshes = meshes,
                textureFetcher = textureFetcher,
                sculpts = sculpts,
                materialFetcher = materialFetcher,
                animFetcher = animFetcher,
                predictivePreloader = predictivePreloader,
                sharedPool = sharedResourcePool,
                legacyMaterialFetcher = legacyMaterialFetcher,
                preloadedCorePayloads = preloadedCorePayloads,
                deferOptionalMaterials = deferOptionalMaterials,
                requestedFilamentApi = preFlight.activeFilamentApi,
                memoryBudgetProfile = memoryBudgetProfile,
                deviceTier = deviceTier,
            )
            val resolvedStatus = filament.vulkanFallbackReason?.let { reason ->
                Log.w(TAG, "Filament Vulkan fell back to OpenGL ES: $reason")
                buildVulkanInitFailureFallback(
                    requested = requested,
                    glesMajor = major,
                    glesMinor = minor,
                    reason = reason,
                    filamentApiPreference = filamentApiPreference,
                    vulkanCapability = vulkanCapability,
                )
            } ?: preFlight.copy(activeFilamentApi = filament.activeFilamentApi)
            filament to resolvedStatus
        } catch (t: Throwable) {
            Log.e(TAG, "Filament initialization failed; falling back to OpenGL ES", t)
            val fallbackStatus = buildInitFailureFallback(
                requested = requested,
                glesMajor = major,
                glesMinor = minor,
                error = t,
                filamentApiPreference = filamentApiPreference,
                vulkanCapability = vulkanCapability,
            )
            val gles = GlesWorldRenderer(
                context = context,
                session = session,
                meshes = meshes,
                textureFetcher = textureFetcher,
                sculpts = sculpts,
                materialFetcher = materialFetcher,
                animFetcher = animFetcher,
                predictivePreloader = predictivePreloader,
                sharedPool = sharedResourcePool,
                legacyMaterialFetcher = legacyMaterialFetcher,
                memoryBudgetProfile = memoryBudgetProfile,
                deviceTier = deviceTier,
            )
            gles to fallbackStatus
        }
    }

    /**
     * Construct a Linkpoint Worlds [PlanetRenderSurface] with automatic Vulkan -> OpenGL ES and
     * Filament -> [app.linkpoint.viewer.world.gles.GlesPlanetRenderer] fallback, returning both
     * the active surface renderer and the resolved [RenderBackendStatus].
     */
    fun createPlanetRendererWithFallback(
        context: Context,
        session: app.linkpoint.core.worlds.WorldSession,
        settings: PlanetRenderSettings = PlanetRenderSettings.DEFAULT,
        deviceTier: app.linkpoint.core.DeviceTier = app.linkpoint.core.DeviceTier.STANDARD,
        memoryBudgetProfile: MemoryBudgetProfile = MemoryBudgetProfile.forAndroidContext(context),
        input: () -> app.linkpoint.core.worlds.MoveInput,
    ): Pair<PlanetRenderSurface, RenderBackendStatus> {
        val (major, minor) = detectDeviceGlEsVersion(context)
        val vulkanCapability = detectDeviceVulkanCapability(context)
        return createPlanetRendererWithFallbackInternal(
            settings = settings,
            glesMajor = major,
            glesMinor = minor,
            vulkanCapability = vulkanCapability,
            filamentInitError = FilamentRuntimeState.initError,
            createFilament = { activeFilamentApi ->
                val filament = PlanetRenderer(
                    context = context,
                    session = session,
                    settings = settings,
                    requestedFilamentApi = activeFilamentApi,
                    deviceTier = deviceTier,
                    memoryBudgetProfile = memoryBudgetProfile,
                    input = input,
                )
                Triple(filament, filament.activeFilamentApi, filament.vulkanFallbackReason)
            },
            createGles = {
                app.linkpoint.viewer.world.gles.GlesPlanetRenderer(
                    context = context,
                    session = session,
                    settings = settings,
                    deviceTier = deviceTier,
                    input = input,
                )
            },
            onLog = { message, error ->
                if (error != null) {
                    Log.e(TAG, message, error)
                } else {
                    Log.w(TAG, message)
                }
            },
        )
    }

    /**
     * Pure-JVM testable fallback factory for Linkpoint Worlds planet renderers, mirroring
     * [createEngineWithFallback] without requiring native Filament or Android EGL handles.
     */
    internal fun <T> createPlanetRendererWithFallbackInternal(
        settings: PlanetRenderSettings,
        glesMajor: Int,
        glesMinor: Int,
        vulkanCapability: VulkanCapabilityInfo,
        filamentInitError: Throwable? = FilamentRuntimeState.initError,
        createFilament: (FilamentBackendApi) -> Triple<T, FilamentBackendApi, RenderFallbackReason?>,
        createGles: () -> T,
        onLog: (String, Throwable?) -> Unit = { _, _ -> },
    ): Pair<T, RenderBackendStatus> {
        val preFlight = evaluatePreFlight(
            requested = settings.renderEngineBackend,
            glesMajor = glesMajor,
            glesMinor = glesMinor,
            filamentApiPreference = settings.filamentGraphicsApi,
            vulkanCapability = vulkanCapability,
            filamentInitError = filamentInitError,
        )
        if (preFlight.activeBackend == RenderEngineBackend.OPENGL_ES) {
            if (preFlight.fallbackOccurred) {
                onLog("Pre-flight PlanetRenderer Filament fallback: ${preFlight.fallbackReason}", null)
            }
            return createGles() to preFlight
        }
        return try {
            val (filament, activeApi, vulkanFallback) = createFilament(preFlight.activeFilamentApi)
            val resolvedStatus = vulkanFallback?.let { reason ->
                onLog("PlanetRenderer Filament Vulkan fell back to OpenGL ES: $reason", null)
                buildVulkanInitFailureFallback(
                    requested = settings.renderEngineBackend,
                    glesMajor = glesMajor,
                    glesMinor = glesMinor,
                    reason = reason,
                    filamentApiPreference = settings.filamentGraphicsApi,
                    vulkanCapability = vulkanCapability,
                )
            } ?: preFlight.copy(activeFilamentApi = activeApi)
            filament to resolvedStatus
        } catch (t: Throwable) {
            onLog("PlanetRenderer Filament initialization failed; falling back to OpenGL ES", t)
            val fallbackStatus = buildInitFailureFallback(
                requested = settings.renderEngineBackend,
                glesMajor = glesMajor,
                glesMinor = glesMinor,
                error = t,
                filamentApiPreference = settings.filamentGraphicsApi,
                vulkanCapability = vulkanCapability,
            )
            createGles() to fallbackStatus
        }
    }
}
