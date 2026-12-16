package app.linkpoint.viewer.world

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import app.linkpoint.core.DeviceHardwareProfile
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.classifyDeviceTier

/**
 * Android startup hardware capability probe backed by the canonical [DeviceHardwareProfile]
 * and [DeviceTier] classifier in `core`.
 *
 * Reads only [ActivityManager], [Runtime], and [RenderBackendProbe] cached metadata without
 * touching EGL, OpenGL ES, or Vulkan driver initialization on the main thread.
 */
object DeviceCapabilityProbe {
    const val BYTES_PER_MIB: Long = 1024L * 1024L
    const val BYTES_PER_GIB: Long = 1024L * 1024L * 1024L

    /** Probe physical RAM (`totalMemBytes`) and `ActivityManager.isLowRamDevice` safely. */
    fun probeMemory(context: Context): Pair<Long, Boolean> = runCatching {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        if (am == null) return@runCatching 0L to false
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        memInfo.totalMem.coerceAtLeast(0L) to am.isLowRamDevice
    }.getOrDefault(0L to false)

    fun probeHardwareProfile(context: Context): DeviceHardwareProfile {
        val am = runCatching {
            context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        }.getOrNull()
        val isLowRamDevice = runCatching { am?.isLowRamDevice == true }.getOrDefault(false)
        val totalRamBytes = runCatching {
            if (am == null) {
                0L
            } else {
                val memInfo = ActivityManager.MemoryInfo()
                am.getMemoryInfo(memInfo)
                memInfo.totalMem.coerceAtLeast(0L)
            }
        }.getOrDefault(0L)
        val memoryClassMb = runCatching { am?.memoryClass ?: 0 }.getOrDefault(0).coerceAtLeast(0)
        val largeMemoryClassMb = runCatching { am?.largeMemoryClass ?: 0 }.getOrDefault(0).coerceAtLeast(0)
        val maxHeapBytes = runCatching { Runtime.getRuntime().maxMemory() }.getOrDefault(0L).coerceAtLeast(0L)
        val mediaPerformanceClass = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { Build.VERSION.MEDIA_PERFORMANCE_CLASS }.getOrDefault(0).coerceAtLeast(0)
        } else {
            0
        }
        val (glesMajor, glesMinor) = runCatching {
            RenderBackendProbe.detectDeviceGlEsVersion(context)
        }.getOrDefault(0 to 0)
        val vulkanCapability = runCatching {
            RenderBackendProbe.detectDeviceVulkanCapability(context, allowEglProbe = false)
        }.getOrNull()
        return DeviceHardwareProfile(
            isLowRamDevice = isLowRamDevice,
            totalRamBytes = totalRamBytes,
            memoryClassMb = memoryClassMb,
            largeMemoryClassMb = largeMemoryClassMb,
            maxHeapBytes = maxHeapBytes,
            mediaPerformanceClass = mediaPerformanceClass,
            glesMajor = glesMajor.coerceAtLeast(0),
            glesMinor = glesMinor.coerceAtLeast(0),
            vulkanSupported = vulkanCapability?.supported == true,
            vulkanMajor = (vulkanCapability?.major ?: 0).coerceAtLeast(0),
            vulkanMinor = (vulkanCapability?.minor ?: 0).coerceAtLeast(0),
            gpuRenderer = vulkanCapability?.gpuRenderer.orEmpty(),
        )
    }

    fun probeDeviceTier(context: Context): DeviceTier = classifyDeviceTier(probeHardwareProfile(context))

    fun probeDefaults(context: Context): DeviceTierDefaults = DeviceTierDefaults.forTier(probeDeviceTier(context))
}
