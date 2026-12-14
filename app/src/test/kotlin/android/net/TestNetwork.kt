package android.net

/**
 * Minimal JVM test double for [Network] that exposes a deterministic [networkHandle] without
 * requiring Robolectric or mocking frameworks.
 */
class TestNetwork(
    private val handle: Long,
) : Network() {
    override fun getNetworkHandle(): Long = handle
}
