package app.linkpoint.viewer

/**
 * Robolectric JVM test [android.app.Application] override that skips native Filament and
 * `filamat-android` `.so` initialization while keeping [bugReporter], [host], and Coil wired.
 */
class TestLinkpointApp : LinkpointApp() {
    override fun initNativeGraphics() {
        // Native Android .so libraries are not loaded on the host JVM.
    }
}
