package app.linkpoint.viewer

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.SecretStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class McpSessionBridgeWireStatusTest {

    @After
    fun tearDown() {
        LocalGridRuntime.update(LocalGridStatus.Stopped)
    }

    private fun allLocalGridStatuses(): List<Pair<LocalGridStatus, String>> = listOf(
        LocalGridStatus.Stopped to "Stopped",
        LocalGridStatus.Starting to "Starting",
        LocalGridStatus.Hosting(
            loginUrl = "http://127.0.0.1:19000/login",
            shareable = false,
            inviteCode = null,
        ) to "Hosting",
        LocalGridStatus.Failed(message = "bind failed") to "Failed",
    )

    private fun newBridge(): McpSessionBridgeImpl {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val rawPrefs = app.getSharedPreferences("mcp_wire_status_test_prefs", Context.MODE_PRIVATE)
        rawPrefs.edit().clear().commit()
        val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val store = SecretStore(rawPrefs, alias = "mcp_wire_status_test_key") { key }
        val prefs = Prefs(sp = rawPrefs, secrets = store)
        prefs.mcpEnabled = false
        val host = ViewerHost(app, prefs)
        return McpSessionBridgeImpl(host)
    }

    @Test
    fun localGridStatusWireNameCoversEverySealedSubclassWithStableAsciiLabels() {
        val cases = allLocalGridStatuses()
        val seenWireNames = mutableSetOf<String>()

        for ((status, expectedWireName) in cases) {
            val actual = status.wireName
            assertTrue("wireName must be non-empty for $status", actual.isNotEmpty())
            assertTrue(
                "wireName '$actual' must contain only printable ASCII letters",
                actual.all { it in 'A'..'Z' || it in 'a'..'z' },
            )
            assertEquals(expectedWireName, actual)
            assertTrue("Duplicate wireName '$actual'", seenWireNames.add(actual))
        }

        assertEquals(4, seenWireNames.size)
    }

    @Test
    fun mcpSessionBridgeSerializesExplicitLocalGridWireStatusInAppStateAndSavedAccounts() {
        val bridge = newBridge()

        for ((status, expectedWireName) in allLocalGridStatuses()) {
            LocalGridRuntime.update(status)

            val appStateResult = runBlocking { bridge.executeTool("get_app_state", buildJsonObject {}) }
            assertFalse(appStateResult.isError)
            val appStateJson: JsonObject = Json.parseToJsonElement(appStateResult.text).jsonObject
            assertEquals(expectedWireName, appStateJson["localGridStatus"]?.jsonPrimitive?.content)

            val stateResourceResult = runBlocking { bridge.readResource("linkpoint://app/state") }
            assertFalse(stateResourceResult.isError)
            val stateResourceJson: JsonObject = Json.parseToJsonElement(stateResourceResult.text).jsonObject
            assertEquals(expectedWireName, stateResourceJson["localGridStatus"]?.jsonPrimitive?.content)

            val accountsResult = runBlocking { bridge.executeTool("list_saved_accounts", buildJsonObject {}) }
            assertFalse(accountsResult.isError)
            val accountsJson: JsonObject = Json.parseToJsonElement(accountsResult.text).jsonObject
            val localGridObj = accountsJson["localGrid"]?.jsonObject
            assertEquals(expectedWireName, localGridObj?.get("status")?.jsonPrimitive?.content)
        }
    }
}
