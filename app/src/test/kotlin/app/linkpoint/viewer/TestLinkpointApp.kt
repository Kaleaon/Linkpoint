package app.linkpoint.viewer

import app.linkpoint.core.DeviceHardwareProfile
import app.linkpoint.core.DeviceTierThresholds

/**
 * Robolectric JVM test [android.app.Application] override that skips native Filament and
 * `filamat-android` `.so` initialization while keeping [bugReporter], [host], and Coil wired.
 *
 * Returns a deterministic mid-range [DeviceHardwareProfile] so Robolectric's 16 MiB default
 * `ShadowActivityManager.memoryClass` does not silently force unrelated tests into `CONSTRAINED`.
 */
class TestLinkpointApp : LinkpointApp() {
    override fun probeDeviceHardwareProfile(): DeviceHardwareProfile = DeviceHardwareProfile(
        isLowRamDevice = false,
        totalRamBytes = 6L * DeviceTierThresholds.BYTES_PER_GIB,
        memoryClassMb = 256,
        largeMemoryClassMb = 512,
        maxHeapBytes = 512L * DeviceTierThresholds.BYTES_PER_MIB,
    )

    override fun initNativeGraphics() {
        // Native Android .so libraries are not loaded on the host JVM.
    }
}
