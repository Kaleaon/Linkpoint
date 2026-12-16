package app.linkpoint.viewer

import android.app.Application
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.awaitState
import app.linkpoint.core.login.Grid
import app.linkpoint.core.mcp.McpAccessScope
import app.linkpoint.core.mcp.McpCatalog
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.SecretStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

private class McpTestSharedPreferences(
    private val mainThread: Thread? = null,
) : SharedPreferences {
    private val map = ConcurrentHashMap<String, Any>()
    val getAllCalls = AtomicInteger(0)
    val mainThreadGetAllCalls = AtomicInteger(0)

    override fun getAll(): MutableMap<String, *> {
        getAllCalls.incrementAndGet()
        if (mainThread != null && Thread.currentThread() === mainThread) {
            mainThreadGetAllCalls.incrementAndGet()
        }
        return LinkedHashMap(map)
    }

    override fun getString(key: String?, defValue: String?): String? = (key?.let { map[it] } as? String) ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = (key?.let { map[it] } as? Set<String>)?.toMutableSet() ?: defValues
    override fun getInt(key: String?, defValue: Int): Int = (key?.let { map[it] } as? Int) ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = (key?.let { map[it] } as? Long) ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = (key?.let { map[it] } as? Float) ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = (key?.let { map[it] } as? Boolean) ?: defValue
    override fun contains(key: String?): Boolean = key != null && map.containsKey(key)

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val updates = LinkedHashMap<String, Any>()
        private val removals = HashSet<String>()
        private var clearAll = false

        override fun putString(key: String, value: String?): SharedPreferences.Editor = apply {
            if (value == null) {
                removals += key
            } else {
                removals -= key
                updates[key] = value
            }
        }
        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = apply {
            if (values == null) {
                removals += key
            } else {
                removals -= key
                updates[key] = values.toSet()
            }
        }
        override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply {
            removals -= key
            updates[key] = value
        }
        override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply {
            removals -= key
            updates[key] = value
        }
        override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply {
            removals -= key
            updates[key] = value
        }
        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply {
            removals -= key
            updates[key] = value
        }
        override fun remove(key: String): SharedPreferences.Editor = apply {
            updates.remove(key)
            removals += key
        }
        override fun clear(): SharedPreferences.Editor = apply {
            clearAll = true
            updates.clear()
            removals.clear()
        }
        override fun commit(): Boolean {
            apply()
            return true
        }
        override fun apply() {
            if (clearAll) map.clear()
            removals.forEach { map.remove(it) }
            map.putAll(updates)
        }
    }

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class McpInternetAndBridgeTest {

    @Test
    fun `Prefs migrates legacy mcpLanEnabled flag and stores internet endpoint URLs safely`() {
        val rawPrefs = McpTestSharedPreferences()
        rawPrefs.edit().putBoolean("mcp_lan_enabled", true).commit()

        val prefs = Prefs(rawPrefs)
        assertEquals(McpAccessScope.LAN, prefs.mcpAccessScope)

        prefs.mcpAccessScope = McpAccessScope.INTERNET_RELAY
        assertEquals(McpAccessScope.INTERNET_RELAY, prefs.mcpAccessScope)
        assertFalse(prefs.mcpLanEnabled)

        prefs.mcpAccessScope = McpAccessScope.REMOTE_PUBLIC
        assertEquals(McpAccessScope.REMOTE_PUBLIC, prefs.mcpAccessScope)
        assertTrue(prefs.mcpLanEnabled)

        prefs.mcpPublicEndpointUrl = "  https://linkpoint.example.com/mcp  "
        assertEquals("https://linkpoint.example.com/mcp", prefs.mcpPublicEndpointUrl)

        prefs.mcpRelayUrl = "  wss://relay.example.com/ws  "
        assertEquals("wss://relay.example.com/ws", prefs.mcpRelayUrl)
    }

    @Test
    fun `Prefs generates and rotates mcpRelayToken independently from mcpBearerToken`() {
        val prefs = Prefs(McpTestSharedPreferences())
        val bearer = prefs.mcpBearerToken
        val relay = prefs.mcpRelayToken

        assertTrue(bearer.length >= 16)
        assertTrue(relay.length >= 16)
        assertFalse("Relay registration token must differ from local MCP Bearer token", bearer == relay)

        val rotatedRelay = prefs.rotateMcpRelayToken()
        assertTrue(rotatedRelay.length >= 16)
        assertFalse(rotatedRelay == relay)
        assertFalse(rotatedRelay == bearer)
    }

    @Test
    fun `McpCatalog exposes full app control and testing tools and resources`() {
        val toolNames = McpCatalog.TOOLS.map { it.name }.toSet()
        assertTrue("get_app_state" in toolNames)
        assertTrue("get_app_diagnostics" in toolNames)
        assertTrue("list_saved_accounts" in toolNames)
        assertTrue("navigate_app" in toolNames)
        assertTrue("manage_session" in toolNames)
        assertTrue("configure_viewer_settings" in toolNames)
        assertTrue("capture_viewport_and_scene" in toolNames)
        assertTrue("run_app_test_suite" in toolNames)
        assertTrue("assert_app_state" in toolNames)
        assertTrue("control_movement" in toolNames)
        assertTrue("teleport_history_action" in toolNames)
        assertTrue("send_social_message" in toolNames)
        assertTrue("wear_or_detach_inventory" in toolNames)

        val resourceUris = McpCatalog.RESOURCES.map { it.uri }.toSet()
        assertTrue("linkpoint://app/state" in resourceUris)
        assertTrue("linkpoint://app/diagnostics" in resourceUris)
        assertTrue("linkpoint://app/render-stats" in resourceUris)
    }

    @Test
    fun `McpBridgeService binds REMOTE_PUBLIC to 127_0_0_1 and LAN strictly to Wi-Fi IPv4`() {
        val remoteBind = McpBridgeService.resolveBindAndAdvertisedHost(McpAccessScope.REMOTE_PUBLIC) {
            "192.168.1.42"
        }
        assertEquals("127.0.0.1" to "127.0.0.1", remoteBind)

        val loopbackBind = McpBridgeService.resolveBindAndAdvertisedHost(McpAccessScope.LOOPBACK) {
            "192.168.1.42"
        }
        assertEquals("127.0.0.1" to "127.0.0.1", loopbackBind)

        val relayBind = McpBridgeService.resolveBindAndAdvertisedHost(McpAccessScope.INTERNET_RELAY) {
            "192.168.1.42"
        }
        assertEquals("127.0.0.1" to "127.0.0.1", relayBind)

        val lanBind = McpBridgeService.resolveBindAndAdvertisedHost(McpAccessScope.LAN) {
            "192.168.1.42"
        }
        assertEquals("192.168.1.42" to "192.168.1.42", lanBind)

        // Fails closed when no Wi-Fi IPv4 is available
        var failedClosed = false
        try {
            McpBridgeService.resolveBindAndAdvertisedHost(McpAccessScope.LAN) { null }
        } catch (_: IllegalStateException) {
            failedClosed = true
        }
        assertTrue("LAN mode must fail closed when no Wi-Fi IPv4 is available", failedClosed)

        // Wi-Fi interface selection ignores cellular, VPN, loopback, and public IPs
        val ignoredNonWifi = McpBridgeService.selectWifiIpv4Address(
            listOf(
                "rmnet0" to "10.24.0.8",
                "tun0" to "10.8.0.2",
                "lo" to "127.0.0.1",
                "wlan0" to "8.8.8.8",
            ),
        )
        assertEquals(null, ignoredNonWifi)

        val pickedWifi = McpBridgeService.selectWifiIpv4Address(
            listOf(
                "rmnet0" to "10.24.0.8",
                "wlan0" to "192.168.4.15",
            ),
        )
        assertEquals("192.168.4.15", pickedWifi)
    }

    @Test
    fun `ViewerHost startup performs zero main-thread Keystore or sp_all operations when mcpEnabled is false`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val mainThread = Thread.currentThread()
        val rawPrefs = McpTestSharedPreferences(mainThread = mainThread)
        val validKey: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

        // Seed two saved passwords and pre-existing encrypted MCP tokens using a separate store.
        val seedStore = SecretStore(rawPrefs, alias = "test_startup") { validKey }
        val seedPrefs = Prefs(sp = rawPrefs, secrets = seedStore)
        seedPrefs.savePassword(Grid.AGNI.key, "Alice Resident", "s3cret-1")
        seedPrefs.savePassword(Grid.AGNI.key, "Bob Resident", "s3cret-2")
        val seededBearer = seedPrefs.mcpBearerToken
        val seededRelay = seedPrefs.mcpRelayToken
        seedPrefs.mcpEnabled = false

        // Reset counters before constructing ViewerHost on the main thread.
        rawPrefs.getAllCalls.set(0)
        rawPrefs.mainThreadGetAllCalls.set(0)
        val keyLoads = AtomicInteger(0)
        val mainThreadKeyLoads = AtomicInteger(0)
        val startupStore = SecretStore(rawPrefs, alias = "test_startup") {
            keyLoads.incrementAndGet()
            if (Thread.currentThread() === mainThread) {
                mainThreadKeyLoads.incrementAndGet()
            }
            validKey
        }
        val prefs = Prefs(sp = rawPrefs, secrets = startupStore)

        val host = ViewerHost(app, prefs)

        // Construction on main thread must perform 0 Keystore IPCs and 0 sp.all scans.
        assertEquals(0, mainThreadKeyLoads.get())
        assertEquals(0, rawPrefs.mainThreadGetAllCalls.get())
        assertEquals(0, keyLoads.get())
        assertEquals("", host.mcpBearerToken.value)
        assertEquals("", host.mcpRelayToken.value)

        // savedPasswordCount hydrates asynchronously on Dispatchers.IO without touching the main thread.
        val _ = runBlocking {
            host.savedPasswordCount.awaitState(timeoutMs = 5_000L, what = "savedPasswordCount hydration") { it == 2 }
        }
        assertEquals(0, rawPrefs.mainThreadGetAllCalls.get())
        assertTrue(rawPrefs.getAllCalls.get() >= 1)
        assertEquals("Keystore must remain untouched while mcpEnabled is false", 0, keyLoads.get())

        // McpAppTestRunner hydrates tokens on demand before validating bearer token entropy.
        val report = runBlocking { McpAppTestRunner.run(host, suite = "security") }
        val bearerCase = report.results.first { it.name == "bearer_token_entropy" }
        assertEquals(McpTestStatus.PASS, bearerCase.status)
        assertEquals(seededBearer, host.mcpBearerToken.value)
        assertEquals(seededRelay, host.mcpRelayToken.value)
        assertEquals("Cached Keystore key must be loaded only once for both token reads", 1, keyLoads.get())
        assertEquals(0, mainThreadKeyLoads.get())

        // Token rotation runs off the main thread and is not overwritten by subsequent ensureMcpTokensLoaded().
        host.rotateMcpBearerToken()
        val rotatedBearer = runBlocking {
            host.mcpBearerToken.awaitState(timeoutMs = 5_000L, what = "rotated MCP bearer token") {
                it.isNotEmpty() && it != seededBearer
            }
        }
        host.rotateMcpRelayToken()
        val rotatedRelay = runBlocking {
            host.mcpRelayToken.awaitState(timeoutMs = 5_000L, what = "rotated MCP relay token") {
                it.isNotEmpty() && it != seededRelay
            }
        }
        assertNotEquals(rotatedBearer, rotatedRelay)

        runBlocking { host.ensureMcpTokensLoaded() }
        assertEquals(rotatedBearer, host.mcpBearerToken.value)
        assertEquals(rotatedRelay, host.mcpRelayToken.value)
        assertEquals(0, mainThreadKeyLoads.get())
    }

    @Test
    fun `ViewerHost hydrates MCP tokens asynchronously on IO when mcpEnabled is true`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val mainThread = Thread.currentThread()
        val rawPrefs = McpTestSharedPreferences(mainThread = mainThread)
        val validKey: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val keyLoads = AtomicInteger(0)
        val mainThreadKeyLoads = AtomicInteger(0)
        val store = SecretStore(rawPrefs, alias = "test_mcp_enabled") {
            keyLoads.incrementAndGet()
            if (Thread.currentThread() === mainThread) {
                mainThreadKeyLoads.incrementAndGet()
            }
            validKey
        }
        val prefs = Prefs(sp = rawPrefs, secrets = store)
        prefs.mcpEnabled = true

        val host = ViewerHost(app, prefs)
        assertEquals(0, mainThreadKeyLoads.get())

        runBlocking {
            val _ = host.mcpBearerToken.awaitState(timeoutMs = 5_000L, what = "MCP bearer token hydration") { it.length >= 22 }
            val _ = host.mcpRelayToken.awaitState(timeoutMs = 5_000L, what = "MCP relay token hydration") { it.length >= 22 }
        }
        assertNotEquals(host.mcpBearerToken.value, host.mcpRelayToken.value)
        assertEquals(0, mainThreadKeyLoads.get())
        assertEquals(1, keyLoads.get())
    }
}
