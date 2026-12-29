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
 * Structured reason explaining why [FilamentGraphicsApi.AUTO] selected OpenGL ES instead of Vulkan.
 * Formatted into localized user-facing text by Compose UI via [stringResource].
 */
sealed interface VulkanAutoSelectionReason {
    data class VulkanUnsupported(val major: Int, val minor: Int) : VulkanAutoSelectionReason
    data class SdkTooOld(val sdkInt: Int, val minSdkInt: Int = RenderBackendProbe.MIN_VULKAN_AUTO_SDK_INT) : VulkanAutoSelectionReason
    data class DriverDenylisted(val driverLabel: String) : VulkanAutoSelectionReason
    data object GpuRendererUnverified : VulkanAutoSelectionReason
    data object RuntimeCrashLatched : VulkanAutoSelectionReason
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

    /** True when the device declares Vulkan 1.2 or newer. */
    val isVulkan12OrHigher: Boolean
        get() = supported && (major > 1 || (major == 1 && minor >= 2))

    /**
     * True when the device declares a Vulkan driver below 1.2 (for example Vulkan 1.0 or 1.1.x).
     * Devices without Vulkan (`supported == false`) return `false`.
     */
    val isVulkanBelow12: Boolean
        get() = supported && major > 0 && !isVulkan12OrHigher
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
    val autoSelectionReason: VulkanAutoSelectionReason? = null,
    val crashRecoveryReverted: Boolean = false,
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

    /** Human-readable requested graphics API label (e.g., `Filament (Vulkan)`, `Filament (Auto)`, `OpenGL ES`). */
    val requestedGraphicsApiLabel: String
        get() = when (requestedBackend) {
            RenderEngineBackend.FILAMENT -> "${requestedBackend.shortLabel} (${requestedFilamentApi.shortLabel})"
            RenderEngineBackend.OPENGL_ES -> requestedBackend.shortLabel
        }

    /** Human-readable active graphics API label (e.g., `Filament (Vulkan)`, `Filament (OpenGL ES)`). */
    val activeGraphicsApiLabel: String
        get() = when (activeBackend) {
            RenderEngineBackend.FILAMENT -> activeFilamentApi.engineLabel
            RenderEngineBackend.OPENGL_ES -> activeBackend.shortLabel
        }

    /** True when the active backend or explicit Filament API differs from what was requested. */
    val isRequestedDifferentFromActive: Boolean
        get() = requestedBackend != activeBackend ||
            (requestedBackend == RenderEngineBackend.FILAMENT && requestedFilamentApi == FilamentGraphicsApi.VULKAN && activeFilamentApi != FilamentBackendApi.VULKAN) ||
            (requestedBackend == RenderEngineBackend.FILAMENT && requestedFilamentApi == FilamentGraphicsApi.OPENGL_ES && activeFilamentApi != FilamentBackendApi.OPENGL_ES)

    /** True when the in-viewport auto-fallback banner should be visible to the user. */
    val showFallbackBanner: Boolean
        get() = fallbackOccurred && !noticeDismissed

    /** True when PBR material and terrain paths are auto-disabled because Filament is running on Vulkan < 1.2. */
    val pbrAutoDisabledForVulkan: Boolean
        get() = RenderBackendProbe.isPbrAutoDisabledForVulkan(
            vulkanCapability = vulkanCapability,
            activeBackend = activeBackend,
            activeFilamentApi = activeFilamentApi,
        )

    /** Effective PBR enablement combining the user preference with the active-backend Vulkan < 1.2 auto-fallback policy. */
    fun effectivePbrEnabled(userEnabled: Boolean): Boolean = RenderBackendProbe.resolveEffectivePbrEnabled(
        userEnabled = userEnabled,
        vulkanCapability = vulkanCapability,
        activeBackend = activeBackend,
        activeFilamentApi = activeFilamentApi,
    )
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

    /** Packed Vulkan 1.2.0 version (`VK_MAKE_VERSION(1, 2, 0)`). */
    const val VULKAN_1_2_VERSION: Int = (1 shl 22) or (2 shl 12)

    /**
     * Returns true when PBR material and terrain paths should be auto-disabled because Filament is
     * actively running on a Vulkan < 1.2 driver.
     */
    fun isPbrAutoDisabledForVulkan(
        vulkanCapability: VulkanCapabilityInfo,
        activeBackend: RenderEngineBackend = RenderEngineBackend.FILAMENT,
        activeFilamentApi: FilamentBackendApi = FilamentBackendApi.VULKAN,
    ): Boolean = activeBackend == RenderEngineBackend.FILAMENT &&
        activeFilamentApi == FilamentBackendApi.VULKAN &&
        vulkanCapability.isVulkanBelow12

    /**
     * Resolve effective PBR material and terrain enablement from the persisted [userEnabled]
     * preference, active render backend/API, and detected [vulkanCapability].
     */
    fun resolveEffectivePbrEnabled(
        userEnabled: Boolean,
        vulkanCapability: VulkanCapabilityInfo,
        activeBackend: RenderEngineBackend = RenderEngineBackend.FILAMENT,
        activeFilamentApi: FilamentBackendApi = FilamentBackendApi.VULKAN,
    ): Boolean = userEnabled && !isPbrAutoDisabledForVulkan(
        vulkanCapability = vulkanCapability,
        activeBackend = activeBackend,
        activeFilamentApi = activeFilamentApi,
    )

    /** Minimum Android API level (Android 11 / API 30) for automatic Vulkan backend selection. */
    const val MIN_VULKAN_AUTO_SDK_INT: Int = Build.VERSION_CODES.R

    /**
     * Substrings identifying GPU drivers or software emulators known to exhibit Vulkan swapchain
     * stalls, missing extensions, or stability regressions in Auto mode.
     */
    internal val VULKAN_DRIVER_DENYLIST: List<String> = DeviceTierThresholds.WEAK_OR_SOFTWARE_GPU_TOKENS

    /**
     * `GL_RENDERER` substrings for software OpenGL ES rasterizers on which Filament's
     * built-in post-processing programs fail to compile (Publish #645: SwiftShader
     * rejects the FXAA fragment shader with a structure-constructor error; Publish
     * #646: the `blitLow` program used by low-quality dynamic-resolution upscaling
     * and by Filament's final-blit path fails identically). Filament aborts the
     * process via an uncaught `PostconditionPanic`, so there is no Java exception
     * to catch after the fact: post-processing (and every pass that schedules a
     * post-processing blit) must be gated off before it is enabled on these
     * renderers; real GPUs are unaffected.
     */
    internal val SOFTWARE_GL_RENDERER_TOKENS: List<String> = listOf(
        "swiftshader",
        "llvmpipe",
        "lavapipe",
        "android emulator",
    )

    /**
     * Android emulator build-identity substrings (fingerprint/model/hardware/product)
     * identifying the same software-renderer environment when no `GL_RENDERER` string
     * has been probed or cached yet, e.g. the managed-device ATD image
     * (`Android/sdk_slim_x86_64/emulator64_x86_64`, hardware `ranchu`).
     */
    internal val EMULATOR_BUILD_TOKENS: List<String> = listOf(
        "sdk_gphone",
        "sdk_slim",
        "emulator64",
        "goldfish",
        "ranchu",
    )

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
        val am = context.getSystemService(ActivityManager::class.java)
        val cfg = am?.deviceConfigurationInfo
        decodeGlEsVersion(cfg?.reqGlEsVersion ?: 0)
    }.getOrDefault(0 to 0)

    /**
     * Probe the device's physical RAM capacity and low-RAM status via Android's [ActivityManager]
     * (`MemoryInfo.totalMem` and `isLowRamDevice`) so renderer and asset cache ceilings respect
     * actual hardware RAM even when `android:largeHeap="true"` is enabled.
     */
    fun detectDeviceMemoryProfile(context: Context): DeviceMemoryProfile = runCatching {
        val am = context.getSystemService(ActivityManager::class.java)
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
            pm.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, VULKAN_1_2_VERSION) -> VULKAN_1_2_VERSION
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
     * Pure classifier: true when Filament post-processing programs must not be
     * enabled on this OpenGL ES renderer, either because [gpuRenderer] names a software rasterizer
     * ([SOFTWARE_GL_RENDERER_TOKENS]) or because the build identity names an Android
     * emulator image ([EMULATOR_BUILD_TOKENS]), which renders through SwiftShader.
     * Unknown/blank inputs return false so real GPUs keep FXAA.
     */
    internal fun isFxaaUnsupportedSoftwareGlRenderer(
        gpuRenderer: String,
        buildFingerprint: String = "",
        deviceModel: String = "",
        hardware: String = "",
        product: String = "",
    ): Boolean {
        val renderer = gpuRenderer.lowercase()
        if (SOFTWARE_GL_RENDERER_TOKENS.any { token -> renderer.contains(token) }) return true
        val buildIdentity = listOf(buildFingerprint, deviceModel, hardware, product)
            .joinToString(" ")
            .lowercase()
        return EMULATOR_BUILD_TOKENS.any { token -> buildIdentity.contains(token) }
    }

    /**
     * Resolve whether `View.AntiAliasing.FXAA` may be enabled on this device's OpenGL ES
     * driver. Uses the cached/persisted `GL_RENDERER` probe (probing once via the
     * existing 1x1 EGL pbuffer when nothing is cached) plus emulator build identity,
     * so the answer is deterministic on first launch and every launch after.
     */
    fun isFxaaSupportedOnOpenGlEs(
        context: Context,
        allowEglProbe: Boolean = true,
    ): Boolean {
        val gpuRenderer = resolveGpuRenderer(
            prefs = runCatching { Prefs(context) }.getOrNull(),
            buildFingerprint = Build.FINGERPRINT.orEmpty(),
            allowEglProbe = allowEglProbe,
        )
        return !isFxaaUnsupportedSoftwareGlRenderer(
            gpuRenderer = gpuRenderer,
            buildFingerprint = Build.FINGERPRINT.orEmpty(),
            deviceModel = Build.MODEL.orEmpty(),
            hardware = Build.HARDWARE.orEmpty(),
            product = Build.PRODUCT.orEmpty(),
        )
    }

    /**
     * Resolve whether Filament post-processing may be enabled on this device's
     * OpenGL ES driver. Same software-renderer gate as [isFxaaSupportedOnOpenGlEs]:
     * Publish #646 proved the `blitLow` post-processing program aborts on
     * SwiftShader exactly like FXAA did in Publish #645, so the whole
     * post-processing stage (dynamic-resolution upscaling, final blit, bloom,
     * color grading, TAA/SSAO/SSR) must stay off there, not just FXAA.
     */
    fun isPostProcessingSupportedOnOpenGlEs(
        context: Context,
        allowEglProbe: Boolean = true,
    ): Boolean = isFxaaSupportedOnOpenGlEs(context, allowEglProbe = allowEglProbe)

    /**
     * Resolve whether Filament GPU bone skinning may be enabled on this
     * device's OpenGL ES driver. Same software-renderer gate as
     * [isFxaaSupportedOnOpenGlEs]: Publish #648 proved the skinning variant
     * of Filament's built-in depth/shadow material ("Filament Default
     * Material") aborts on SwiftShader with "Vertex shader active uniforms
     * exceed GL_MAX_VERTEX_UNIFORM_VECTORS (256)" -- the dynamically indexed
     * bone-transform array alone exceeds the 256-vector vertex uniform
     * budget the emulator translator reports, and Filament aborts via an
     * uncaught `PostconditionPanic`, so there is no Java exception to catch.
     * Skinned renderables must therefore never be built on these renderers;
     * the CPU skinning path renders the same posed geometry instead. Real
     * GPUs (and Vulkan, which never consults this gate) keep GPU skinning.
     */
    fun isGpuSkinningSupportedOnOpenGlEs(context: Context): Boolean = isFxaaSupportedOnOpenGlEs(context)

    /**
     * Resolve whether Filament shadow mapping may be enabled on this device's
     * OpenGL ES driver. Same software-renderer gate as [isFxaaSupportedOnOpenGlEs]:
     * Publish #649 (with the #648 CPU-skinning gate in place, so no skinning
     * variant was built) hung in the multi-teleport soak at teleport-cycle-3 --
     * no crash, no link error, and no logcat after the cycle marker for the
     * remaining 114 s until the instrumentation run was killed (status -1,
     * 10 of 27 tests). The remaining multi-pass feature on this renderer is
     * shadow mapping: the default shadow detail runs a 3-cascade CSM
     * (1536-class maps) plus screen-space contact shadows, so every lit
     * material carries the shadow-sampling variant and every caster is drawn
     * into each cascade through Filament's built-in depth material -- the
     * same "Filament Default Material" program family that aborted in
     * Publish #648 -- all rasterized by the SwiftShader translator, with
     * cascade/contact/map-size transitions re-compiling those variants as
     * the frame governor steps down under load. Shadow mapping must
     * therefore never be enabled on these renderers; the scene renders
     * unshadowed instead. Real GPUs (and Vulkan, which never consults this
     * gate) keep shadows.
     */
    fun isShadowsSupportedOnOpenGlEs(context: Context): Boolean = isFxaaSupportedOnOpenGlEs(context)

    /**
     * Resolve whether Filament static hardware instancing (`RenderableManager.Builder.instances`)
     * may be enabled on this device's OpenGL ES driver. Software OpenGL ES 3.0 renderers with a
     * 256 vertex uniform vector cap stay on individual renderables to avoid `CONFIG_MAX_INSTANCES`
     * uniform-array link failures.
     */
    fun isStaticInstancingSupportedOnOpenGlEs(context: Context): Boolean = isFxaaSupportedOnOpenGlEs(context)

    /**
     * Resolve whether eager background Filament shader variant precompilation
     * (`Material.compile(CompilerPriorityQueue.HIGH, ...)`) may run on this device's OpenGL ES
     * driver. Software OpenGL ES renderers (SwiftShader/llvmpipe/Android emulator) must skip
     * background precompilation and compile only the exact active variants lazily on draw:
     * queuing 180+ HIGH-priority GLSL variant compilations at startup -- including `SKINNING` and
     * `SHADOW_RECEIVER` variants that exceed SwiftShader's 256 vertex uniform vector cap or wedge
     * its translator -- saturates/aborts Filament's compiler thread during the multi-teleport soak.
     * Real GPUs (and Vulkan, which never consults this gate) keep eager variant warmup.
     */
    fun isShaderVariantWarmupSupportedOnOpenGlEs(context: Context): Boolean = isFxaaSupportedOnOpenGlEs(context)

    /**
     * Resolve whether GPU-side `Texture.generateMipmaps(engine)` may run on this device's OpenGL ES
     * driver. Software OpenGL ES renderers (SwiftShader/llvmpipe/Android emulator) stall/wedge
     * Filament's backend thread on `glGenerateMipmap(GL_TEXTURE_2D_ARRAY)` for `SRGB8_A8` terrain
     * detail arrays (and heavy uncompressed mip chains) during multi-teleport soaks. Gating GPU
     * mipmap generation off on software OpenGL ES falls back to single-level (`levels = 1`)
     * uncompressed textures while keeping pre-generated CPU mip chains for compressed textures;
     * Vulkan and real OpenGL ES GPUs keep full GPU mipmap generation.
     */
    fun isGpuMipmapGenerationSupportedOnOpenGlEs(context: Context): Boolean = isFxaaSupportedOnOpenGlEs(context)

    /**
     * Resolve whether Filament's heavy `shadingModel : lit` PBR materials (`prim_lit*`,
     * `terrain`) may be bound on this device's OpenGL ES driver. On software OpenGL ES renderers
     * (SwiftShader/llvmpipe/Android emulator), where post-processing, HDR, IBL, shadows,
     * refraction, SSR, SSAO, and GPU skinning are already gated off, compiling and drawing the
     * full Cook-Torrance PBR + bentNormals + multiBounceAO + 7-sampler `prim_lit` shader on the
     * first populated world frame permanently wedges Filament's `FEngine::loop` thread. Gating
     * lit materials off on software OpenGL ES routes prims, avatars, and terrain to the existing
     * lightweight unlit diffuse materials (`prim`, `prim_mask`, `prim_blend`) with sRGB output;
     * Vulkan and real OpenGL ES GPUs keep full PBR lit shading unchanged.
     */
    fun isLitMaterialSupportedOnOpenGlEs(context: Context): Boolean = isFxaaSupportedOnOpenGlEs(context)

    /**
     * Substrings in native tombstone traces or exit messages that uniquely identify a crash in
     * Filament's Vulkan backend (e.g., Filament 1.82.0's `CommandBufferAgeCounter` precondition
     * panic after a failed `vkQueueSubmit`).
     */
    internal val FILAMENT_VULKAN_NATIVE_CRASH_TOKENS: List<String> = listOf(
        "commandbufferagecounter",
        "vulkancommands",
        "vulkanswapchain",
        "vkqueuesubmit",
        "vkwaitforfences",
        "filamentvulkan",
    )

    internal const val VULKAN_RUNTIME_CRASH_FALLBACK_DETAIL: String =
        "previous Vulkan session crashed natively"

    /**
     * Returns `true` when [stackTrace] or [message] from an `ApplicationExitInfo`
     * `REASON_CRASH_NATIVE` record indicates a Filament Vulkan backend native crash.
     */
    fun isFilamentVulkanNativeCrashTrace(
        stackTrace: String,
        message: String = "",
    ): Boolean {
        val haystack = "$message\n$stackTrace".lowercase()
        if (haystack.isBlank()) return false
        if (FILAMENT_VULKAN_NATIVE_CRASH_TOKENS.any { token -> haystack.contains(token) }) {
            return true
        }
        return haystack.contains("libfilament-jni.so") && haystack.contains("libvulkan")
    }

    /**
     * Returns `true` when a previously latched Vulkan Auto-mode fallback applies to the current
     * device build fingerprint. Automatically resets when `Build.FINGERPRINT` changes after an
     * OS/driver update.
     */
    fun isVulkanAutoFallbackActive(
        storedFingerprint: String,
        currentFingerprint: String = Build.FINGERPRINT.orEmpty(),
    ): Boolean {
        val stored = storedFingerprint.trim()
        val current = currentFingerprint.trim()
        if (stored.isEmpty()) return false
        return if (current.isEmpty()) true else stored == current
    }

    /** Convenience check reading [Prefs.vulkanAutoFallbackFingerprint] safely from [context]. */
    fun isVulkanAutoFallbackActive(
        context: Context,
        currentFingerprint: String = Build.FINGERPRINT.orEmpty(),
    ): Boolean {
        val stored = runCatching { Prefs(context).vulkanAutoFallbackFingerprint }.getOrDefault("")
        return isVulkanAutoFallbackActive(stored, currentFingerprint)
    }

    /** Latch the Auto-mode Vulkan -> OpenGL ES fallback for the current build fingerprint. */
    fun recordVulkanAutoFallback(
        prefs: Prefs,
        currentFingerprint: String = Build.FINGERPRINT.orEmpty(),
    ) {
        val normalized = currentFingerprint.trim().ifEmpty { "unknown" }
        if (prefs.vulkanAutoFallbackFingerprint != normalized) {
            prefs.vulkanAutoFallbackFingerprint = normalized
        }
    }

    /** Clear any latched Auto-mode Vulkan -> OpenGL ES fallback when the user explicitly retries Vulkan. */
    fun clearVulkanAutoFallback(prefs: Prefs) {
        if (prefs.vulkanAutoFallbackFingerprint.isNotEmpty()) {
            prefs.vulkanAutoFallbackFingerprint = ""
        }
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
        vulkanRuntimeFallbackActive: Boolean = false,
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
                val autoDowngradeReason: VulkanAutoSelectionReason? = when {
                    !vulkanHardwareEligible -> VulkanAutoSelectionReason.VulkanUnsupported(
                        major = vulkanCapability.major,
                        minor = vulkanCapability.minor,
                    )

                    vulkanCapability.sdkInt < MIN_VULKAN_AUTO_SDK_INT -> VulkanAutoSelectionReason.SdkTooOld(
                        sdkInt = vulkanCapability.sdkInt,
                    )

                    isVulkanDriverDenylisted(vulkanCapability) -> VulkanAutoSelectionReason.DriverDenylisted(
                        driverLabel = vulkanCapability.gpuRenderer.trim()
                            .ifEmpty { vulkanCapability.deviceModel.trim() }
                            .ifEmpty { vulkanCapability.board.trim() },
                    )

                    vulkanCapability.gpuRenderer.isBlank() -> VulkanAutoSelectionReason.GpuRendererUnverified

                    else -> null
                }
                val eligibleAutoVulkan = autoDowngradeReason == null
                if (eligibleAutoVulkan && vulkanRuntimeFallbackActive) {
                    RenderBackendStatus(
                        requestedBackend = requested,
                        activeBackend = RenderEngineBackend.FILAMENT,
                        detectedGlesMajor = glesMajor,
                        detectedGlesMinor = glesMinor,
                        fallbackOccurred = true,
                        fallbackReason = RenderFallbackReason.VulkanInitFailed(VULKAN_RUNTIME_CRASH_FALLBACK_DETAIL),
                        noticeDismissed = false,
                        requestedFilamentApi = filamentApiPreference,
                        activeFilamentApi = FilamentBackendApi.OPENGL_ES,
                        vulkanCapability = vulkanCapability,
                        autoSelectionReason = VulkanAutoSelectionReason.RuntimeCrashLatched,
                    )
                } else {
                    RenderBackendStatus(
                        requestedBackend = requested,
                        activeBackend = RenderEngineBackend.FILAMENT,
                        detectedGlesMajor = glesMajor,
                        detectedGlesMinor = glesMinor,
                        fallbackOccurred = false,
                        fallbackReason = null,
                        noticeDismissed = false,
                        requestedFilamentApi = filamentApiPreference,
                        activeFilamentApi = if (eligibleAutoVulkan) FilamentBackendApi.VULKAN else FilamentBackendApi.OPENGL_ES,
                        vulkanCapability = vulkanCapability,
                        autoSelectionReason = autoDowngradeReason,
                    )
                }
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

    /** Encode a persistent crash-recovery notice for a reverted Filament attempt. */
    fun encodeCrashRecoveryNotice(apiPreference: FilamentGraphicsApi): String = encodeRenderAttemptMarker(apiPreference)

    /** Decode a persisted crash-recovery notice back to the interrupted [FilamentGraphicsApi], or null if none. */
    fun decodeCrashRecoveryNotice(notice: String?): FilamentGraphicsApi? {
        val parts = notice?.trim()?.split(":") ?: return null
        if (parts.size != 2) return null
        if (RenderEngineBackend.byKey(parts[0]) != RenderEngineBackend.FILAMENT) return null
        return FilamentGraphicsApi.byKey(parts[1])
    }

    /** Short diagnostic detail describing an interrupted Filament startup for [apiPreference]. */
    fun crashRecoveryDetail(apiPreference: FilamentGraphicsApi): String = "previous Filament (${apiPreference.shortLabel}) start did not finish"

    /**
     * Parse the interrupted [FilamentGraphicsApi] from a leftover render-attempt [marker] when
     * [persistedBackend] is still [RenderEngineBackend.FILAMENT], or return null if no recovery
     * is needed.
     */
    fun interruptedRenderAttemptApi(
        marker: String?,
        persistedBackend: RenderEngineBackend,
    ): FilamentGraphicsApi? {
        if (persistedBackend != RenderEngineBackend.FILAMENT) return null
        return decodeCrashRecoveryNotice(marker)
    }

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
        val api = interruptedRenderAttemptApi(marker = marker, persistedBackend = persistedBackend) ?: return null
        return crashRecoveryDetail(api)
    }

    /** Build a fallback status representing a persisted crash-recovery revert to OpenGL ES. */
    fun buildCrashRecoveryFallback(
        apiPreference: FilamentGraphicsApi,
        glesMajor: Int,
        glesMinor: Int,
        vulkanCapability: VulkanCapabilityInfo = VulkanCapabilityInfo(),
    ): RenderBackendStatus = buildInitFailureFallback(
        requested = RenderEngineBackend.FILAMENT,
        glesMajor = glesMajor,
        glesMinor = glesMinor,
        error = IllegalStateException(crashRecoveryDetail(apiPreference)),
        filamentApiPreference = apiPreference,
        vulkanCapability = vulkanCapability,
    ).copy(crashRecoveryReverted = true)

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
        vulkanRuntimeFallbackActive: Boolean = false,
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
            vulkanRuntimeFallbackActive = vulkanRuntimeFallbackActive,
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
        audioPcmTapProvider: VideoAudioPcmTapProvider? = null,
        multiHudState: MultiHudState = MultiHudState(),
        onHudStateMutated: (immediate: Boolean) -> Unit = {},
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
            vulkanRuntimeFallbackActive = isVulkanAutoFallbackActive(context),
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
                multiHudState = multiHudState,
                onHudStateMutated = onHudStateMutated,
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
                audioPcmTapProvider = audioPcmTapProvider,
                multiHudState = multiHudState,
                onHudStateMutated = onHudStateMutated,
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
                multiHudState = multiHudState,
                onHudStateMutated = onHudStateMutated,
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
        detectedGlesMajor: Int? = null,
        detectedGlesMinor: Int? = null,
        detectedVulkanCapability: VulkanCapabilityInfo? = null,
        input: () -> app.linkpoint.core.worlds.MoveInput,
    ): Pair<PlanetRenderSurface, RenderBackendStatus> {
        val (major, minor) = if (detectedGlesMajor != null && detectedGlesMinor != null) {
            detectedGlesMajor to detectedGlesMinor
        } else {
            detectDeviceGlEsVersion(context)
        }
        val vulkanCapability = detectedVulkanCapability ?: detectDeviceVulkanCapability(context)
        return createPlanetRendererWithFallbackInternal(
            settings = settings,
            glesMajor = major,
            glesMinor = minor,
            vulkanCapability = vulkanCapability,
            filamentInitError = FilamentRuntimeState.initError,
            vulkanRuntimeFallbackActive = isVulkanAutoFallbackActive(context),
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
        vulkanRuntimeFallbackActive: Boolean = false,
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
            vulkanRuntimeFallbackActive = vulkanRuntimeFallbackActive,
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
