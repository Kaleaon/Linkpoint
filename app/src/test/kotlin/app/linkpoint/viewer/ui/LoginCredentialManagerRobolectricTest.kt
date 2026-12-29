package app.linkpoint.viewer.ui

import android.app.Activity
import android.content.Context
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.login.Grid
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.viewer.LoginUi
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.SavedAccountProfile
import app.linkpoint.viewer.security.CredentialGetResult
import app.linkpoint.viewer.security.CredentialSaveResult
import app.linkpoint.viewer.security.LoginCredentialGateway
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class LoginCredentialManagerRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class FakeLoginCredentialGateway(
        var getResult: CredentialGetResult = CredentialGetResult.NoCredential,
        var saveResult: CredentialSaveResult = CredentialSaveResult.Saved,
    ) : LoginCredentialGateway {
        val getCount = AtomicInteger(0)
        val savedRequests = CopyOnWriteArrayList<Pair<String, String>>()
        val observedActivities = CopyOnWriteArrayList<Activity>()

        override suspend fun getPasswordCredential(activity: Activity): CredentialGetResult {
            observedActivities.add(activity)
            val _ = getCount.incrementAndGet()
            return getResult
        }

        override suspend fun savePasswordCredential(
            activity: Activity,
            id: String,
            password: String,
        ): CredentialSaveResult {
            observedActivities.add(activity)
            savedRequests.add(id to password)
            return saveResult
        }
    }

    private fun successLoginHttp(): Http {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val secureSessionId = UUID.randomUUID()
        val responseBody = """<?xml version="1.0"?><methodResponse><params><param><value><struct>
            <member><name>login</name><value><string>true</string></value></member>
            <member><name>agent_id</name><value><string>$agentId</string></value></member>
            <member><name>session_id</name><value><string>$sessionId</string></value></member>
            <member><name>secure_session_id</name><value><string>$secureSessionId</string></value></member>
            <member><name>circuit_code</name><value><i4>4242</i4></value></member>
            <member><name>sim_ip</name><value><string>127.0.0.1</string></value></member>
            <member><name>sim_port</name><value><i4>13001</i4></value></member>
            <member><name>seed_capability</name><value><string>https://sim.example.org/seed</string></value></member>
            <member><name>first_name</name><value><string>Jane</string></value></member>
            <member><name>last_name</name><value><string>Doe</string></value></member>
            <member><name>region_x</name><value><i4>256000</i4></value></member>
            <member><name>region_y</name><value><i4>256256</i4></value></member>
            <member><name>mfa_hash</name><value><string>device-mfa-hash-should-never-be-saved-to-cm</string></value></member>
        </struct></value></param></params></methodResponse>""".toByteArray(Charsets.UTF_8)

        return object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(200, responseBody)
        }
    }

    private fun failedLoginHttp(): Http {
        val responseBody = """<?xml version="1.0"?><methodResponse><params><param><value><struct>
            <member><name>login</name><value><string>false</string></value></member>
            <member><name>reason</name><value><string>key</string></value></member>
            <member><name>message</name><value><string>Invalid password</string></value></member>
        </struct></value></param></params></methodResponse>""".toByteArray(Charsets.UTF_8)

        return object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(200, responseBody)
        }
    }

    private fun buildHost(
        prefsName: String,
        gateway: LoginCredentialGateway,
        httpOverride: Http? = null,
    ): ViewerHost {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val sp = app.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        sp.edit().clear().commit()
        val prefs = Prefs(sp)
        return ViewerHost(
            app = app,
            prefs = prefs,
            httpOverride = httpOverride,
            credentialGatewayOverride = gateway,
        )
    }

    @Test
    fun selectingMockedPasswordCredentialFillsGridNamePasswordAndClearsErrorBanner() {
        val gateway = FakeLoginCredentialGateway(
            getResult = CredentialGetResult.Success(
                id = "Jane Doe@osgrid",
                password = "SuperSecretAltPassword!",
            ),
        )
        val host = buildHost("cm_select_fills_fields", gateway)
        // Seed a saved account so cold-launch auto-prompt does not fire before our explicit click.
        host.savedAccounts.value = host.prefs.upsertSavedAccount(
            SavedAccountProfile(
                gridKey = Grid.AGNI.key,
                gridLabel = Grid.AGNI.label,
                residentName = "Existing Alt",
            ),
        )
        host.loginUi.value = LoginUi.Failed(message = "Prior login failed", code = "key")

        try {
            composeRule.setContent {
                LinkpointApp(host)
            }

            val _ = composeRule.onNodeWithTag("login_error_alert").assertExists()

            val button = composeRule.onNodeWithTag("login_use_saved_credential_button")
            val _ = button.performScrollTo()
            val _ = button.performClick()
            composeRule.waitForIdle()

            assertEquals(1, gateway.getCount.get())
            assertTrue("Gateway must receive an Activity context", gateway.observedActivities.isNotEmpty())
            assertEquals(Grid.OSGRID.key, host.prefs.gridKey)
            assertEquals(LoginUi.Idle, host.loginUi.value)
            composeRule.onNodeWithTag("login_error_alert").assertDoesNotExist()
            val _ = composeRule.onNodeWithTag("login_grid_selector").assertTextContains(Grid.OSGRID.label)
            val _ = composeRule.onNodeWithTag("login_name_input").assertTextContains("Jane Doe")
            val draft = host.currentLoginFormDraft("${Grid.OSGRID.key}|Jane Doe")
            assertEquals("SuperSecretAltPassword!", draft?.password)
        } finally {
            host.scope.cancel()
        }
    }

    @Test
    fun nonGmsUnsupportedOrCancelledCredentialPromptFallsBackSilentlyWithoutErrors() {
        val gateway = FakeLoginCredentialGateway(
            getResult = CredentialGetResult.Unsupported,
        )
        val host = buildHost("cm_unsupported_fallback", gateway)

        try {
            composeRule.setContent {
                LinkpointApp(host)
            }
            composeRule.waitForIdle()

            // Cold-launch auto-prompt ran once when savedAccounts was empty.
            assertEquals(1, gateway.getCount.get())
            assertEquals(LoginUi.Idle, host.loginUi.value)
            composeRule.onNodeWithTag("login_error_alert").assertDoesNotExist()

            // Explicit tap returning Cancelled marks dismissal and stays silent.
            gateway.getResult = CredentialGetResult.Cancelled
            val button = composeRule.onNodeWithTag("login_use_saved_credential_button")
            val _ = button.performScrollTo()
            val _ = button.performClick()
            composeRule.waitForIdle()

            assertEquals(2, gateway.getCount.get())
            assertTrue(host.credentialPromptDismissedThisSession)
            assertEquals(LoginUi.Idle, host.loginUi.value)
            composeRule.onNodeWithTag("login_error_alert").assertDoesNotExist()
        } finally {
            host.scope.cancel()
        }
    }

    @Test
    fun successfulRemoteLoginEmitsOneShotCreatePasswordRequestWithGridQualifiedId() {
        val gateway = FakeLoginCredentialGateway(
            getResult = CredentialGetResult.NoCredential,
            saveResult = CredentialSaveResult.Saved,
        )
        val host = buildHost("cm_save_on_remote_success", gateway, httpOverride = successLoginHttp())
        host.prefs.setTosAccepted(Grid.OSGRID.key, true)

        try {
            composeRule.setContent {
                LinkpointApp(host)
            }
            composeRule.waitForIdle()

            host.login(
                grid = Grid.OSGRID,
                name = "Jane Doe",
                password = "FreshPassword123",
                remember = true,
                start = "last",
                mfaToken = "",
                savePassword = true,
                tosAccepted = true,
                passwordEditedManually = true,
            )

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                gateway.savedRequests.isNotEmpty()
            }
            composeRule.waitForIdle()

            assertEquals(1, gateway.savedRequests.size)
            assertEquals("Jane Doe@osgrid" to "FreshPassword123", gateway.savedRequests.single())
            assertNull("One-shot save request must be consumed", host.pendingCredentialSave.value)
            assertTrue(
                "SavedAccountProfile metadata must be persisted on successful login",
                host.savedAccounts.value.any { it.gridKey == Grid.OSGRID.key && it.residentName == "Jane Doe" },
            )
        } finally {
            host.cancelLogin()
            host.scope.cancel()
        }
    }

    @Test
    fun failedLoginAndLocalGridLoginDoNotEmitCredentialSaveRequest() {
        val gateway = FakeLoginCredentialGateway(
            getResult = CredentialGetResult.NoCredential,
            saveResult = CredentialSaveResult.Saved,
        )
        val host = buildHost("cm_no_save_on_failure", gateway, httpOverride = failedLoginHttp())
        host.prefs.setTosAccepted(Grid.AGNI.key, true)

        try {
            composeRule.setContent {
                LinkpointApp(host)
            }
            composeRule.waitForIdle()

            host.login(
                grid = Grid.AGNI,
                name = "Jane Doe",
                password = "WrongPassword",
                remember = true,
                start = "last",
                mfaToken = "",
                savePassword = true,
                tosAccepted = true,
                passwordEditedManually = true,
            )

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                host.loginUi.value is LoginUi.Failed
            }
            composeRule.waitForIdle()

            assertTrue("Failed login must never emit a save request", gateway.savedRequests.isEmpty())
            assertNull(host.pendingCredentialSave.value)
        } finally {
            host.cancelLogin()
            host.scope.cancel()
        }
    }

    @Test
    fun nonManualRemoteLoginAndLocalGridLoginDoNotEmitCredentialSaveRequest() {
        val gateway = FakeLoginCredentialGateway(
            getResult = CredentialGetResult.NoCredential,
            saveResult = CredentialSaveResult.Saved,
        )
        val host = buildHost("cm_no_save_non_manual_or_local", gateway, httpOverride = successLoginHttp())
        host.prefs.setTosAccepted(Grid.OSGRID.key, true)

        try {
            composeRule.setContent {
                LinkpointApp(host)
            }
            composeRule.waitForIdle()

            // Remote login where password was NOT entered/edited manually (e.g. filled from Credential Manager or SecretStore).
            host.login(
                grid = Grid.OSGRID,
                name = "Jane Doe",
                password = "StoredPassword123",
                remember = true,
                start = "last",
                mfaToken = "",
                savePassword = true,
                tosAccepted = true,
                passwordEditedManually = false,
            )

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                host.savedAccounts.value.any { it.gridKey == Grid.OSGRID.key && it.residentName == "Jane Doe" }
            }
            composeRule.waitForIdle()

            assertTrue(
                "Remote login with passwordEditedManually=false must not re-prompt to save",
                gateway.savedRequests.isEmpty(),
            )
            assertNull(host.pendingCredentialSave.value)
        } finally {
            host.cancelLogin()
            host.scope.cancel()
        }

        // Local grid login must also never emit a save request even with passwordEditedManually=true.
        val localGateway = FakeLoginCredentialGateway()
        val localHost = buildHost("cm_no_save_local_grid", localGateway, httpOverride = successLoginHttp())
        try {
            localHost.login(
                grid = Grid.LOCAL,
                name = "Local Tester",
                password = "local-secret",
                remember = true,
                start = "last",
                mfaToken = "",
                savePassword = true,
                tosAccepted = true,
                passwordEditedManually = true,
            )
            assertNull(localHost.pendingCredentialSave.value)
            assertTrue(localGateway.savedRequests.isEmpty())
        } finally {
            localHost.cancelLogin()
            localHost.scope.cancel()
        }
    }
}
