package app.linkpoint.viewer.world

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import app.linkpoint.core.DeviceHardwareProfile
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.classifyDeviceTier

/**
 * Android hardware capability probe executed once during application startup to classify the
 * device into a [DeviceTier] before [app.linkpoint.viewer.data.Prefs] and
 * [app.linkpoint.viewer.ViewerHost] initialize.
 */
object DeviceCapabilityProbe {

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
        return DeviceHardwareProfile(
            isLowRamDevice = isLowRamDevice,
            totalRamBytes = totalRamBytes,
            memoryClassMb = memoryClassMb,
            largeMemoryClassMb = largeMemoryClassMb,
            maxHeapBytes = maxHeapBytes,
            mediaPerformanceClass = mediaPerformanceClass,
        )
    }

    fun probeDeviceTier(context: Context): DeviceTier = classifyDeviceTier(probeHardwareProfile(context))

    fun probeDefaults(context: Context): DeviceTierDefaults = DeviceTierDefaults.forTier(probeDeviceTier(context))
}
