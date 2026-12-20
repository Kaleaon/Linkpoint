package app.linkpoint.viewer

import app.linkpoint.core.DeviceHardwareProfile
import app.linkpoint.core.DeviceTierThresholds
import app.linkpoint.viewer.data.OfflineOutboxStore
import kotlinx.coroutines.Dispatchers
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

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

    @Volatile
    var simulateNoExternalCacheDir: Boolean = false

    override fun getExternalCacheDir(): File? = if (simulateNoExternalCacheDir) null else super.getExternalCacheDir()

    override fun initNativeGraphics() {
        // Native Android .so libraries are not loaded on the host JVM.
    }

    private val testOutboxKey: SecretKey by lazy {
        KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    }

    override fun onHostCreated(host: ViewerHost) {
        host.toneRotationDispatcher = Dispatchers.Unconfined
        host.offlineOutboxStore = OfflineOutboxStore(
            rootDir = File(filesDir, "offline_outbox"),
            keyProvider = { testOutboxKey },
        )
    }

    override fun onTerminate() {
        hostOrNull?.let { initializedHost ->
            try {
                initializedHost.close()
            } catch (_: Throwable) {
                // Best-effort cleanup during Robolectric teardown.
            }
        }
        super.onTerminate()
    }
}
