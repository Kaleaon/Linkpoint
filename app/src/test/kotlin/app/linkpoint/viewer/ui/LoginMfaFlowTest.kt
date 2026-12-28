package app.linkpoint.viewer.ui

import android.content.SharedPreferences
import app.linkpoint.core.login.AccountKey
import app.linkpoint.core.login.Grid
import app.linkpoint.viewer.LOCAL_GRID_BACKGROUND_START_MESSAGE
import app.linkpoint.viewer.LOCAL_GRID_START_TIMEOUT_MS
import app.linkpoint.viewer.LocalGridStatus
import app.linkpoint.viewer.LoginUi
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.ensureLocalGridReady
import app.linkpoint.viewer.resolveLocalLoginTarget
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

private class MfaTestSharedPreferences : SharedPreferences {
    val data = LinkedHashMap<String, Any?>()

    override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
    override fun getString(key: String?, defValue: String?): String? = (data[key] as? String) ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = (data[key] as? Set<String>)?.toMutableSet() ?: defValues
    override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
    override fun contains(key: String?): Boolean = data.containsKey(key)

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val staged = LinkedHashMap<String, Any?>()
        private val removals = HashSet<String>()
        private var clearAll = false

        override fun putString(key: String, value: String?): SharedPreferences.Editor = apply {
            if (value == null) {
                removals += key
            } else {
                removals -= key
                staged[key] = value
            }
        }
        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = apply {
            if (values == null) {
                removals += key
            } else {
                removals -= key
                staged[key] = values.toSet()
            }
        }
        override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply {
            removals -= key
            staged[key] = value
        }
        override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply {
            removals -= key
            staged[key] = value
        }
        override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply {
            removals -= key
            staged[key] = value
        }
        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply {
            removals -= key
            staged[key] = value
        }
        override fun remove(key: String): SharedPreferences.Editor = apply {
            staged.remove(key)
            removals += key
        }
        override fun clear(): SharedPreferences.Editor = apply {
            clearAll = true
            staged.clear()
            removals.clear()
        }
        override fun commit(): Boolean {
            apply()
            return true
        }
        override fun apply() {
            if (clearAll) data.clear()
            for (k in removals) data.remove(k)
            data.putAll(staged)
        }
    }

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
}

class LoginMfaFlowTest {

    @Test
    fun mfaFieldIsShownOnlyOnChallengeOrWhenInputExists() {
        assertFalse(LoginMfaUiLogic.shouldShowMfaField(LoginUi.Idle, Grid.AGNI.key, ""))
        assertFalse(LoginMfaUiLogic.shouldShowMfaField(LoginUi.Idle, Grid.ADITI.key, ""))
        assertFalse(LoginMfaUiLogic.shouldShowMfaField(LoginUi.Idle, Grid.OSGRID.key, ""))
        assertFalse(LoginMfaUiLogic.shouldShowMfaField(LoginUi.Idle, Grid.LOCAL.key, ""))
        assertTrue(
            LoginMfaUiLogic.shouldShowMfaField(
                LoginUi.NeedsMfa("Enter your 6-digit code"),
                Grid.AGNI.key,
                "",
            ),
        )
        assertTrue(
            LoginMfaUiLogic.shouldShowMfaField(
                LoginUi.NeedsMfa("Enter your 6-digit code"),
                Grid.OSGRID.key,
                "",
            ),
        )
        assertTrue(LoginMfaUiLogic.shouldShowMfaField(LoginUi.Idle, Grid.AGNI.key, "123456"))
        assertTrue(LoginMfaUiLogic.shouldShowMfaField(LoginUi.Idle, Grid.OSGRID.key, "123456"))
    }

    @Test
    fun submitGatingAllowsInitialLoginWithoutMfaAndRequiresCodeDuringNeedsMfa() {
        // Initial login on Agni without MFA code is allowed (for non-2FA accounts or trusted devices).
        assertTrue(
            LoginMfaUiLogic.canSubmitLogin(
                ui = LoginUi.Idle,
                name = "Chris Resident",
                password = "secret",
                tosAccepted = true,
                customStartMode = false,
                hasSelectedDestination = false,
                mfaInput = "",
            ),
        )

        // Once the grid returns mfa_challenge, submitting an empty or whitespace/dash-only code is blocked.
        val needsMfa = LoginUi.NeedsMfa("Enter the code from your authenticator app.")
        assertFalse(
            LoginMfaUiLogic.canSubmitLogin(
                ui = needsMfa,
                name = "Chris Resident",
                password = "secret",
                tosAccepted = true,
                customStartMode = false,
                hasSelectedDestination = false,
                mfaInput = "",
            ),
        )
        assertFalse(
            LoginMfaUiLogic.canSubmitLogin(
                ui = needsMfa,
                name = "Chris Resident",
                password = "secret",
                tosAccepted = true,
                customStartMode = false,
                hasSelectedDestination = false,
                mfaInput = "  -  ",
            ),
        )

        // Entering a valid 6-digit code (with or without spacing/dashes) enables submission immediately.
        assertTrue(
            LoginMfaUiLogic.canSubmitLogin(
                ui = needsMfa,
                name = "Chris Resident",
                password = "secret",
                tosAccepted = true,
                customStartMode = false,
                hasSelectedDestination = false,
                mfaInput = "123 456",
            ),
        )

        // Empty password is blocked by default, but permitted when passwordOptional is true (hosted Grid.LOCAL).
        assertFalse(
            LoginMfaUiLogic.canSubmitLogin(
                ui = LoginUi.Idle,
                name = "Chris Resident",
                password = "",
                tosAccepted = true,
                customStartMode = false,
                hasSelectedDestination = false,
                mfaInput = "",
            ),
        )
        assertTrue(
            LoginMfaUiLogic.canSubmitLogin(
                ui = LoginUi.Idle,
                name = "Chris Resident",
                password = "",
                tosAccepted = true,
                customStartMode = false,
                hasSelectedDestination = false,
                mfaInput = "",
                passwordOptional = true,
            ),
        )
    }

    @Test
    fun filterMfaInputStripsUnsupportedCharactersAndCapsLength() {
        assertEquals("123 456", LoginMfaUiLogic.filterMfaInput("123 456"))
        assertEquals("123-456", LoginMfaUiLogic.filterMfaInput("123-456!@#"))
        assertEquals("123456", LoginMfaUiLogic.filterMfaInput("123\u00A0456"))
        assertEquals(32, LoginMfaUiLogic.filterMfaInput("9".repeat(50)).length)
    }

    @Test
    fun clearMfaHashRemovesOnlyTargetAccountEntry() {
        val sp = MfaTestSharedPreferences()
        val prefs = Prefs(sp)
        val targetKey = AccountKey.mfaStorageKey(Grid.AGNI.key, "Chris Resident")
        val otherKey = AccountKey.mfaStorageKey(Grid.AGNI.key, "Other Resident")
        sp.edit()
            .putString(targetKey, "encrypted-stale-hash")
            .putString(otherKey, "encrypted-other-hash")
            .apply()

        // Equivalent username spelling ("chris.resident") clears the same account's MFA hash.
        prefs.clearMfaHash(Grid.AGNI.key, "chris.resident")
        assertFalse(sp.contains(targetKey))
        assertTrue(sp.contains(otherKey))
    }

    @Test
    fun submitBlockerReasonExplainsEveryDisabledStateAndBypassesTosForLocalGrid() {
        // Missing both credentials
        val missingBoth = LoginMfaUiLogic.submitBlockerReason(
            ui = LoginUi.Idle,
            gridLabel = Grid.AGNI.label,
            name = " ",
            password = "",
            tosAccepted = false,
            customStartMode = false,
            hasSelectedDestination = false,
            mfaInput = "",
        )
        assertEquals(
            LoginSubmitBlocker(app.linkpoint.viewer.R.string.shell_login_blocker_enter_name_and_password),
            missingBoth,
        )

        // Missing password only
        val missingPass = LoginMfaUiLogic.submitBlockerReason(
            ui = LoginUi.Idle,
            gridLabel = Grid.AGNI.label,
            name = "Alex Resident",
            password = "",
            tosAccepted = true,
            customStartMode = false,
            hasSelectedDestination = false,
            mfaInput = "",
        )
        assertEquals(
            LoginSubmitBlocker(app.linkpoint.viewer.R.string.shell_login_blocker_enter_password),
            missingPass,
        )

        // Invalid custom start destination
        val invalidStart = LoginMfaUiLogic.submitBlockerReason(
            ui = LoginUi.Idle,
            gridLabel = Grid.AGNI.label,
            name = "Alex Resident",
            password = "secret",
            tosAccepted = true,
            customStartMode = true,
            hasSelectedDestination = false,
            mfaInput = "",
        )
        assertEquals(
            LoginSubmitBlocker(app.linkpoint.viewer.R.string.shell_login_blocker_invalid_start_location),
            invalidStart,
        )

        // Missing MFA code during NeedsMfa
        val missingMfa = LoginMfaUiLogic.submitBlockerReason(
            ui = LoginUi.NeedsMfa("Enter code"),
            gridLabel = Grid.AGNI.label,
            name = "Alex Resident",
            password = "secret",
            tosAccepted = true,
            customStartMode = false,
            hasSelectedDestination = false,
            mfaInput = "",
        )
        assertEquals(
            LoginSubmitBlocker(app.linkpoint.viewer.R.string.shell_login_blocker_enter_mfa_code),
            missingMfa,
        )

        // Unchecked ToS on external grid names the grid clearly
        val missingTos = LoginMfaUiLogic.submitBlockerReason(
            ui = LoginUi.Idle,
            gridLabel = Grid.AGNI.label,
            name = "Alex Resident",
            password = "secret",
            tosAccepted = false,
            customStartMode = false,
            hasSelectedDestination = false,
            mfaInput = "",
            requiresTos = LoginMfaUiLogic.requiresTermsAcceptance(Grid.AGNI.key),
        )
        assertEquals(
            LoginSubmitBlocker(app.linkpoint.viewer.R.string.shell_login_blocker_accept_grid_tos, Grid.AGNI.label),
            missingTos,
        )

        // On-device Local Region bypasses ToS gating completely
        assertFalse(LoginMfaUiLogic.requiresTermsAcceptance(Grid.LOCAL.key))
        assertTrue(LoginMfaUiLogic.requiresTermsAcceptance(Grid.AGNI.key))
        assertTrue(LoginMfaUiLogic.requiresTermsAcceptance(Grid.ADITI.key))
        assertTrue(LoginMfaUiLogic.requiresTermsAcceptance(Grid.OSGRID.key))

        assertNull(
            LoginMfaUiLogic.submitBlockerReason(
                ui = LoginUi.Idle,
                gridLabel = Grid.LOCAL.label,
                name = "Alex Resident",
                password = "secret",
                tosAccepted = false,
                customStartMode = false,
                hasSelectedDestination = false,
                mfaInput = "",
                requiresTos = LoginMfaUiLogic.requiresTermsAcceptance(Grid.LOCAL.key),
            ),
        )
        assertTrue(
            LoginMfaUiLogic.canSubmitLogin(
                ui = LoginUi.Idle,
                name = "Alex Resident",
                password = "secret",
                tosAccepted = false,
                customStartMode = false,
                hasSelectedDestination = false,
                mfaInput = "",
                requiresTos = LoginMfaUiLogic.requiresTermsAcceptance(Grid.LOCAL.key),
            ),
        )
    }

    @Test
    fun ensureLocalGridReadyAutoStartsAndAwaitsHostingOrSurfacesFailureAndTimeout() = runBlocking {
        assertEquals(10_000L, LOCAL_GRID_START_TIMEOUT_MS)

        // 1. Already hosting: returns immediately without calling startLocalGrid
        val hosting = LocalGridStatus.Hosting("http://127.0.0.1:9000/login", shareable = false, inviteCode = null)
        val alreadyHostingFlow = MutableStateFlow<LocalGridStatus>(hosting)
        var startCalls = 0
        val ready1 = ensureLocalGridReady(statusFlow = alreadyHostingFlow, timeoutMs = 500L) {
            startCalls++
        }
        assertEquals(hosting, ready1)
        assertEquals(0, startCalls)

        // 2. Stopped -> calls startLocalGrid and awaits Hosting
        val stoppedFlow = MutableStateFlow<LocalGridStatus>(LocalGridStatus.Stopped)
        startCalls = 0
        val ready2 = ensureLocalGridReady(statusFlow = stoppedFlow, timeoutMs = 1_000L) {
            startCalls++
            stoppedFlow.value = LocalGridStatus.Starting
            launch {
                delay(20L)
                stoppedFlow.value = hosting
            }
        }
        assertEquals(1, startCalls)
        assertEquals(hosting, ready2)

        // 3. Previously Failed -> restarts cleanly and surfaces fresh failure if startup fails
        val failedFlow = MutableStateFlow<LocalGridStatus>(LocalGridStatus.Failed("stale error"))
        startCalls = 0
        val ready3 = ensureLocalGridReady(statusFlow = failedFlow, timeoutMs = 1_000L) {
            startCalls++
            failedFlow.value = LocalGridStatus.Starting
            launch {
                delay(20L)
                failedFlow.value = LocalGridStatus.Failed("Port 9000 already in use")
            }
        }
        assertEquals(1, startCalls)
        assertEquals(LocalGridStatus.Failed("Port 9000 already in use"), ready3)

        // 4. Timeout while stuck in Starting -> returns bounded Failed status
        val stuckFlow = MutableStateFlow<LocalGridStatus>(LocalGridStatus.Stopped)
        val ready4 = ensureLocalGridReady(statusFlow = stuckFlow, timeoutMs = 50L) {
            stuckFlow.value = LocalGridStatus.Starting
        }
        assertTrue(ready4 is LocalGridStatus.Failed)

        // 5. Stopped or Failed in background (canStartInForeground = false) -> skips startLocalGrid
        val backgroundStoppedFlow = MutableStateFlow<LocalGridStatus>(LocalGridStatus.Stopped)
        startCalls = 0
        val ready5 = ensureLocalGridReady(
            statusFlow = backgroundStoppedFlow,
            timeoutMs = 500L,
            canStartInForeground = false,
        ) {
            startCalls++
        }
        assertEquals(0, startCalls)
        assertEquals(LocalGridStatus.Failed(LOCAL_GRID_BACKGROUND_START_MESSAGE), ready5)

        val backgroundFailedFlow = MutableStateFlow<LocalGridStatus>(LocalGridStatus.Failed("stale error"))
        startCalls = 0
        val ready6 = ensureLocalGridReady(
            statusFlow = backgroundFailedFlow,
            timeoutMs = 500L,
            canStartInForeground = false,
        ) {
            startCalls++
        }
        assertEquals(0, startCalls)
        assertEquals(LocalGridStatus.Failed(LOCAL_GRID_BACKGROUND_START_MESSAGE), ready6)

        // 6. Already Hosting in background (canStartInForeground = false) -> returns Hosting immediately
        startCalls = 0
        val ready7 = ensureLocalGridReady(
            statusFlow = alreadyHostingFlow,
            timeoutMs = 500L,
            canStartInForeground = false,
        ) {
            startCalls++
        }
        assertEquals(0, startCalls)
        assertEquals(hosting, ready7)
    }

    @Test
    fun loginScreenStreamlinesTopBarBugReportButtonAndInlineHelpers() {
        val direct = File("src/main/kotlin/app/linkpoint/viewer/ui/LoginScreen.kt")
        val loginSrc = (if (direct.exists()) direct else File("app/src/main/kotlin/app/linkpoint/viewer/ui/LoginScreen.kt")).readText()

        assertFalse("Top bar must not render login_mcp_button", loginSrc.contains("login_mcp_button"))
        assertTrue("StartupOverlay.MCP_AGENT navigation must remain supported", loginSrc.contains("StartupOverlay.MCP_AGENT"))
        assertTrue("Send bug report button must be gated on savedCrashCount > 0", loginSrc.contains("if (savedCrashCount > 0)"))
        assertTrue("Inline submit blocker helper must be tagged", loginSrc.contains("login_submit_blocker_reason"))
        assertTrue("Local simulator status line must be tagged", loginSrc.contains("login_local_grid_status"))
    }

    @Test
    fun loginRecoveryActionsRespectGridUrlsAndFailureCode() {
        // Official SL grids expose register, password, and help URLs; LOCAL hides all recovery links.
        assertEquals(Grid.AGNI.registerUrl, LoginRecoveryUiLogic.registerUrl(Grid.AGNI))
        assertEquals(Grid.AGNI.passwordUrl, LoginRecoveryUiLogic.passwordUrl(Grid.AGNI))
        assertEquals(Grid.AGNI.helpUrl, LoginRecoveryUiLogic.helpUrl(Grid.AGNI))
        assertEquals(null, LoginRecoveryUiLogic.registerUrl(Grid.LOCAL))
        assertEquals(null, LoginRecoveryUiLogic.passwordUrl(Grid.LOCAL))
        assertEquals(null, LoginRecoveryUiLogic.helpUrl(Grid.LOCAL))

        // Idle and Working states never show error-alert recovery actions.
        assertFalse(LoginRecoveryUiLogic.shouldShowResetPassword(LoginUi.Idle, Grid.AGNI))
        assertFalse(LoginRecoveryUiLogic.shouldShowHelpInError(LoginUi.Idle, Grid.AGNI))
        assertFalse(LoginRecoveryUiLogic.shouldShowResetPassword(LoginUi.Working, Grid.AGNI))

        // Credential failures show both Reset password and Need help logging in? on Agni.
        val badCreds = LoginUi.Failed("The name or password is incorrect.", code = "bad_credentials")
        assertTrue(LoginRecoveryUiLogic.shouldShowResetPassword(badCreds, Grid.AGNI))
        assertTrue(LoginRecoveryUiLogic.shouldShowHelpInError(badCreds, Grid.AGNI))
        assertFalse(LoginRecoveryUiLogic.shouldShowResetPassword(badCreds, Grid.LOCAL))
        assertFalse(LoginRecoveryUiLogic.shouldShowHelpInError(badCreds, Grid.LOCAL))

        // Generic OpenSim login_failed also allows Reset password when the grid provides a passwordUrl.
        val genericFail = LoginUi.Failed("Login failed", code = "login_failed")
        assertTrue(LoginRecoveryUiLogic.shouldShowResetPassword(genericFail, Grid.AGNI))
        assertTrue(LoginRecoveryUiLogic.shouldShowHelpInError(genericFail, Grid.AGNI))

        // Non-credential failures hide Reset password while keeping Need help logging in? available.
        for (code in listOf("already_logged_in", "terms", "account_disabled", "update_required", "critical_message")) {
            val nonCredFailure = LoginUi.Failed("Refused", code = code)
            assertFalse("Expected Reset password hidden for $code", LoginRecoveryUiLogic.shouldShowResetPassword(nonCredFailure, Grid.AGNI))
            assertTrue("Expected Help shown for $code", LoginRecoveryUiLogic.shouldShowHelpInError(nonCredFailure, Grid.AGNI))
        }

        // Unsafe URL schemes on a custom grid are ignored by recovery helpers.
        val unsafeGrid = Grid(
            key = "custom-unsafe-12345678",
            label = "Unsafe",
            loginUrl = "https://unsafe.example:8002/",
            registerUrl = "javascript:alert(1)",
            passwordUrl = "file:///etc/passwd",
            helpUrl = "ftp://unsafe.example/help",
        )
        assertEquals(null, LoginRecoveryUiLogic.registerUrl(unsafeGrid))
        assertEquals(null, LoginRecoveryUiLogic.passwordUrl(unsafeGrid))
        assertEquals(null, LoginRecoveryUiLogic.helpUrl(unsafeGrid))
        assertFalse(LoginRecoveryUiLogic.shouldShowResetPassword(badCreds, unsafeGrid))
        assertFalse(LoginRecoveryUiLogic.shouldShowHelpInError(badCreds, unsafeGrid))
    }

    @Test
    fun passwordIsOptionalOnlyForLocalGridAndAllowsBlankPasswordSubmission() {
        assertTrue(LoginMfaUiLogic.isPasswordOptional(Grid.LOCAL.key))
        assertFalse(LoginMfaUiLogic.isPasswordOptional(Grid.AGNI.key))
        assertFalse(LoginMfaUiLogic.isPasswordOptional(Grid.ADITI.key))
        assertFalse(LoginMfaUiLogic.isPasswordOptional(Grid.OSGRID.key))
        assertFalse(LoginMfaUiLogic.isPasswordOptional("custom-grid-1234"))

        // Grid.LOCAL allows login submission with an empty password and without ToS acceptance.
        assertNull(
            LoginMfaUiLogic.submitBlockerReason(
                ui = LoginUi.Idle,
                gridLabel = Grid.LOCAL.label,
                name = "Alex Resident",
                password = "",
                tosAccepted = false,
                customStartMode = false,
                hasSelectedDestination = false,
                mfaInput = "",
                requiresTos = LoginMfaUiLogic.requiresTermsAcceptance(Grid.LOCAL.key),
                passwordOptional = LoginMfaUiLogic.isPasswordOptional(Grid.LOCAL.key),
            ),
        )
        assertTrue(
            LoginMfaUiLogic.canSubmitLogin(
                ui = LoginUi.Idle,
                name = "Alex Resident",
                password = "",
                tosAccepted = false,
                customStartMode = false,
                hasSelectedDestination = false,
                mfaInput = "",
                requiresTos = LoginMfaUiLogic.requiresTermsAcceptance(Grid.LOCAL.key),
                passwordOptional = LoginMfaUiLogic.isPasswordOptional(Grid.LOCAL.key),
            ),
        )

        // External grids still block empty passwords even when ToS is accepted.
        assertFalse(
            LoginMfaUiLogic.canSubmitLogin(
                ui = LoginUi.Idle,
                name = "Alex Resident",
                password = "",
                tosAccepted = true,
                customStartMode = false,
                hasSelectedDestination = false,
                mfaInput = "",
                requiresTos = LoginMfaUiLogic.requiresTermsAcceptance(Grid.AGNI.key),
                passwordOptional = LoginMfaUiLogic.isPasswordOptional(Grid.AGNI.key),
            ),
        )
    }

    @Test
    fun resolveLocalLoginTargetUsesPostStartupHostingUrlAndSecret() = runBlocking {
        val statusFlow = MutableStateFlow<LocalGridStatus>(LocalGridStatus.Stopped)
        var runtimeSecret: String? = null
        val liveUrl = "http://127.0.0.1:41234/login"

        val readyStatus = ensureLocalGridReady(statusFlow = statusFlow, timeoutMs = 1_000L) {
            statusFlow.value = LocalGridStatus.Starting
            launch {
                delay(20L)
                runtimeSecret = "generated-local-secret"
                statusFlow.value = LocalGridStatus.Hosting(
                    loginUrl = liveUrl,
                    shareable = false,
                    inviteCode = null,
                )
            }
        }

        val resolved = resolveLocalLoginTarget(
            grid = Grid.LOCAL,
            enteredPassword = "",
            readyStatus = readyStatus,
            activeSecret = runtimeSecret,
        )
        assertEquals(liveUrl, resolved.grid.loginUrl)
        assertEquals("generated-local-secret", resolved.password)

        // If activeSecret is unexpectedly null while Hosting, fall back to the entered password.
        val fallbackResolved = resolveLocalLoginTarget(
            grid = Grid.LOCAL,
            enteredPassword = "lan-invite-code",
            readyStatus = readyStatus,
            activeSecret = null,
        )
        assertEquals(liveUrl, fallbackResolved.grid.loginUrl)
        assertEquals("lan-invite-code", fallbackResolved.password)

        // Non-local grids are never rewritten even if a Hosting status and secret are passed.
        val externalResolved = resolveLocalLoginTarget(
            grid = Grid.AGNI,
            enteredPassword = "user-pass",
            readyStatus = readyStatus,
            activeSecret = "generated-local-secret",
        )
        assertEquals(Grid.AGNI, externalResolved.grid)
        assertEquals("user-pass", externalResolved.password)
    }
}
