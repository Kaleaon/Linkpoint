package app.linkpoint.core

import app.linkpoint.core.chat.AutoReplaceImportFailureReason
import app.linkpoint.core.chat.AutoReplaceImportResult
import app.linkpoint.core.chat.AutoReplaceLlsdCodec
import app.linkpoint.core.inventory.LinkBulkFailureKind
import app.linkpoint.core.inventory.LinkBulkOperationError
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginFailure
import app.linkpoint.core.login.LoginFailureReason
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.login.LoginTransportException
import app.linkpoint.core.login.LoginValidationException
import app.linkpoint.core.model.DisconnectReason
import app.linkpoint.core.model.SessionNoticeReason
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.net.ErrorRecoveryManager
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.HttpResponseTooLargeException
import app.linkpoint.core.net.NetworkMonitor
import app.linkpoint.core.net.RecoveryErrorCode
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.UUID

class TypedCoreReasonsTest {
    private val baseReq = LoginRequest(
        grid = Grid.AGNI,
        username = "Test Resident",
        password = "secret",
        deviceId = "device-test",
        tosAccepted = true,
    )

    private fun fakeHttp(handler: suspend (String, ByteArray) -> HttpResponse): Http = object : Http {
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
        ): HttpResponse = handler(url, body)
    }

    @Test
    fun loginDescribeFailureEmitsTypedReasonsAndPreservesEnglishDebugMessage() {
        val badCreds = LoginClient.describeFailure(mapOf("reason" to "key", "message" to "grid detail"))
        assertEquals(LoginFailureReason.BadCredentials, badCreds.typedReason)
        assertEquals("The name or password is incorrect.", badCreds.debugMessage)

        val mfaChallenge = LoginClient.describeFailure(mapOf("reason" to "mfa_challenge", "message" to "Enter TOTP"))
        assertEquals(LoginFailureReason.MfaChallenge("Enter TOTP"), mfaChallenge.typedReason)
        assertTrue(mfaChallenge.mfaRequired)

        val mfaFailed = LoginClient.describeFailure(mapOf("reason" to "mfa_failure", "message" to "Bad code"))
        assertEquals(LoginFailureReason.MfaFailed("Bad code"), mfaFailed.typedReason)
        assertTrue(mfaFailed.mfaRequired)

        val presence = LoginClient.describeFailure(mapOf("reason" to "presence"))
        assertEquals(LoginFailureReason.AlreadyLoggedIn, presence.typedReason)

        val tos = LoginClient.describeFailure(mapOf("reason" to "tos"))
        assertEquals(LoginFailureReason.TermsOfServiceRequired, tos.typedReason)

        val update = LoginClient.describeFailure(mapOf("reason" to "update"))
        assertEquals(LoginFailureReason.UpdateRequired, update.typedReason)

        val critical = LoginClient.describeFailure(mapOf("reason" to "critical", "message" to "Maintenance tonight"))
        assertEquals(LoginFailureReason.CriticalMessage("Maintenance tonight"), critical.typedReason)
        assertTrue(critical.debugMessage.contains("Maintenance tonight"))

        val disabled = LoginClient.describeFailure(mapOf("reason" to "disabled"))
        assertEquals(LoginFailureReason.AccountDisabled, disabled.typedReason)

        val unknown = LoginClient.describeFailure(mapOf("reason" to "other", "message" to "Custom refusal"))
        assertEquals(LoginFailureReason.GridRefused("Custom refusal"), unknown.typedReason)
    }

    @Test
    fun loginInputValidationEmitsTypedReasonsWhileRemainingIllegalArgumentException() {
        val emptyName = assertThrows(LoginValidationException::class.java) {
            val _ = LoginClient.parseName("   ")
        }
        assertEquals(LoginFailureReason.MissingAvatarName, emptyName.typedReason)
        assertTrue(emptyName is IllegalArgumentException)

        val badChars = assertThrows(LoginValidationException::class.java) {
            val _ = LoginClient.parseName("Alice <script>")
        }
        assertEquals(LoginFailureReason.InvalidAvatarNameCharacters, badChars.typedReason)

        val badStart = assertThrows(LoginValidationException::class.java) {
            val _ = LoginClient.normalizeStart("uri:Bad/Region&abc&def&ghi")
        }
        assertEquals(LoginFailureReason.InvalidStartLocation, badStart.typedReason)

        val emptyPassword = assertThrows(LoginValidationException::class.java) {
            val _ = LoginClient.buildParams(baseReq.copy(password = ""))
        }
        assertEquals(LoginFailureReason.MissingPassword, emptyPassword.typedReason)
    }

    @Test
    fun loginRedirectValidationEmitsTypedReasons() {
        val downgrade = assertThrows(LoginFailure::class.java) {
            val _ = LoginClient.validateLoginRedirectTarget(
                "https://login.agni.lindenlab.com/cgi-bin/login.cgi",
                "http://login.agni.lindenlab.com/cgi-bin/login.cgi",
            )
        }
        assertEquals(LoginFailureReason.RedirectHttpsDowngrade, downgrade.typedReason)

        val crossDomain = assertThrows(LoginFailure::class.java) {
            val _ = LoginClient.validateLoginRedirectTarget(
                "https://login.agni.lindenlab.com/cgi-bin/login.cgi",
                "https://evil.example.com/login",
            )
        }
        assertEquals(LoginFailureReason.RedirectCrossDomain("evil.example.com"), crossDomain.typedReason)

        val invalidTarget = assertThrows(LoginFailure::class.java) {
            val _ = LoginClient.validateLoginRedirectTarget(
                "https://login.agni.lindenlab.com/cgi-bin/login.cgi",
                "ftp://login.agni.lindenlab.com/login",
            )
        }
        assertEquals(LoginFailureReason.RedirectInvalidTarget, invalidTarget.typedReason)
    }

    @Test
    fun loginTransportAndSizeErrorsEmitTypedReasons() = runBlocking {
        val httpErr = runCatching {
            LoginClient.login(fakeHttp { _, _ -> HttpResponse(503, ByteArray(0)) }, baseReq)
        }.exceptionOrNull()
        assertTrue(httpErr is IOException)
        assertTrue(httpErr is LoginTransportException)
        assertEquals(LoginFailureReason.HttpStatus(503), (httpErr as LoginTransportException).typedReason)

        val tooLargeErr = runCatching {
            LoginClient.login(
                fakeHttp { _, _ -> throw HttpResponseTooLargeException(1024) },
                baseReq,
            )
        }.exceptionOrNull() as LoginFailure
        assertEquals(LoginFailureReason.ResponseTooLarge(1024), tooLargeErr.typedReason)

        val timeoutErr = runCatching {
            LoginClient.login(
                fakeHttp { _, _ ->
                    delay(500)
                    HttpResponse(200, ByteArray(0))
                },
                baseReq,
                overallTimeoutMs = 50L,
            )
        }.exceptionOrNull()
        assertTrue(timeoutErr is LoginTransportException)
        assertTrue((timeoutErr as LoginTransportException).typedReason is LoginFailureReason.Timeout)
    }

    @Test
    fun errorRecoveryManagerEmitsTypedRecoveryErrorCodeAndKeepsEnglishDebugMessage() = runBlocking {
        val monitor = object : NetworkMonitor {
            private val onlineState = MutableStateFlow(true)
            override val isOnline: StateFlow<Boolean> = onlineState
            override val isMetered: StateFlow<Boolean> = MutableStateFlow(false)
            override val networkGeneration: StateFlow<Long> = MutableStateFlow(0L)
            override fun setOnlineStatus(online: Boolean) {
                onlineState.value = online
            }
        }
        val manager = ErrorRecoveryManager(monitor)
        manager.enqueueRetry(
            category = "caps",
            code = "CAPS_FETCH",
            description = "Fetch seed capabilities",
            maxRetries = 2,
        ) {
            throw IOException("Simulated network timeout")
        }

        val active = manager.activeError.value
        assertNotNull(active)
        assertEquals(2, active!!.maxRetries)
        assertEquals(2, active.attempts)
        assertEquals(RecoveryErrorCode.RetriesExhausted(2), active.errorCode)
        assertEquals("Operation failed after 2 retries", active.debugMessage)
        assertTrue(manager.telemetryLogs.value.any { it.code == "CAPS_FETCH_EXHAUSTED" && it.message.contains("Max retries reached") })
    }

    @Test
    fun viewerNoticeCarriesTypedDisconnectAndSessionNoticeReasons() {
        val unresponsive = ViewerNotice.Disconnected("The simulator stopped responding")
        assertEquals(DisconnectReason.SimulatorUnresponsive, unresponsive.typedReason)
        assertEquals("The simulator stopped responding", unresponsive.debugMessage)

        val kicked = ViewerNotice.Disconnected(reason = "Maintenance reboot", kicked = true)
        assertEquals(DisconnectReason.KickedByGrid("Maintenance reboot"), kicked.typedReason)

        val eqExpired = ViewerNotice.Disconnected(
            reason = "The region's event queue expired (HTTP 404)",
            typedReason = DisconnectReason.EventQueueExpired,
        )
        assertEquals(DisconnectReason.EventQueueExpired, eqExpired.typedReason)

        val rlvaErr = ViewerNotice.Error(
            text = "Flying is restricted by RLVa",
            typedReason = SessionNoticeReason.RlvaFlyingRestricted,
        )
        assertEquals(SessionNoticeReason.RlvaFlyingRestricted, rlvaErr.typedReason)
        assertEquals("Flying is restricted by RLVa", rlvaErr.debugMessage)

        val brokenLinks = ViewerNotice.Error(
            text = "Skipped 3 broken outfit links",
            typedReason = SessionNoticeReason.BrokenOutfitLinksSkipped(3),
            reasonCode = ViewerNotice.REASON_BROKEN_OUTFIT_LINKS,
        )
        assertEquals(SessionNoticeReason.BrokenOutfitLinksSkipped(3), brokenLinks.typedReason)
        assertEquals("Skipped 3 broken outfit links", brokenLinks.debugMessage)

        val restartCancelled = ViewerNotice.Info(
            text = "Sandbox restart has been canceled.",
            typedReason = SessionNoticeReason.RegionRestartCancelled(
                regionName = "Sandbox",
                serverDetail = null,
            ),
        )
        assertEquals(
            SessionNoticeReason.RegionRestartCancelled(regionName = "Sandbox", serverDetail = null),
            restartCancelled.typedReason,
        )
        assertEquals("Sandbox restart has been canceled.", restartCancelled.debugMessage)
    }

    @Test
    fun linkBulkOperationErrorCarriesStructuredFieldsAndEnglishDebugMessage() {
        val folderId = UUID(0L, 42L)
        val err = LinkBulkOperationError(
            kind = LinkBulkFailureKind.CREATE_FAILED,
            folderId = folderId,
            folderName = "Summer Outfit",
            detail = "HTTP 503",
        )
        assertEquals(LinkBulkFailureKind.CREATE_FAILED, err.kind)
        assertEquals(folderId, err.folderId)
        assertEquals("Summer Outfit", err.folderName)
        assertEquals("HTTP 503", err.detail)
        assertEquals("HTTP 503", err.debugMessage)

        val errWithoutDetail = LinkBulkOperationError(
            kind = LinkBulkFailureKind.CREATE_FAILED,
            folderId = folderId,
            folderName = "Summer Outfit",
        )
        assertTrue(errWithoutDetail.debugMessage.contains("Summer Outfit"))
    }

    @Test
    fun autoReplaceImportFailureCarriesStructuredReasonAndEnglishDebugMessage() {
        val empty = AutoReplaceLlsdCodec.importFromXml("   ") as AutoReplaceImportResult.Failure
        assertEquals(AutoReplaceImportFailureReason.EmptyInput, empty.reason)
        assertTrue(empty.debugMessage.isNotBlank())

        val malformed = AutoReplaceLlsdCodec.importFromXml("<llsd><broken") as AutoReplaceImportResult.Failure
        assertTrue(malformed.reason is AutoReplaceImportFailureReason.MalformedXml)
        assertTrue(malformed.debugMessage.isNotBlank())

        val notMap = AutoReplaceLlsdCodec.importFromXml("<llsd><array /></llsd>") as AutoReplaceImportResult.Failure
        assertEquals(AutoReplaceImportFailureReason.RootElementNotMap, notMap.reason)

        val missingKeys = AutoReplaceLlsdCodec.importFromXml("<llsd><map /></llsd>") as AutoReplaceImportResult.Failure
        assertEquals(AutoReplaceImportFailureReason.MissingExpectedKeys, missingKeys.reason)

        val noValidLists = AutoReplaceLlsdCodec.importFromXml(
            "<llsd><map><key>Lists</key><map><key>Bad</key><string>not-a-map</string></map></map></llsd>",
        ) as AutoReplaceImportResult.Failure
        assertEquals(AutoReplaceImportFailureReason.NoValidLists, noValidLists.reason)
    }

    @Test
    fun allCoreMainNoticeEmissionsSpecifyNonGenericTypedReasons() {
        val coreMainDir = listOf(
            File("src/main/kotlin"),
            File("core/src/main/kotlin"),
        ).firstOrNull { it.isDirectory }
            ?: error("Could not locate core/src/main/kotlin from ${File(".").absolutePath}")

        val violations = mutableListOf<String>()
        coreMainDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val text = file.readText()
                for (prefix in listOf("ViewerNotice.Error(", "ViewerNotice.Info(")) {
                    var pos = 0
                    while (true) {
                        val idx = text.indexOf(prefix, pos)
                        if (idx == -1) break
                        var depth = 0
                        var inString = false
                        var escaped = false
                        var i = idx + prefix.length - 1
                        while (i < text.length) {
                            val ch = text[i]
                            if (inString) {
                                if (escaped) {
                                    escaped = false
                                } else if (ch == '\\') {
                                    escaped = true
                                } else if (ch == '"') {
                                    inString = false
                                }
                            } else {
                                when (ch) {
                                    '"' -> inString = true

                                    '(' -> depth++

                                    ')' -> {
                                        depth--
                                        if (depth == 0) {
                                            val call = text.substring(idx, i + 1)
                                            val line = text.substring(0, idx).count { it == '\n' } + 1
                                            if (!call.contains("typedReason")) {
                                                violations += "${file.name}:$line missing typedReason"
                                            }
                                            if (call.contains("SessionNoticeReason.Generic")) {
                                                violations += "${file.name}:$line uses SessionNoticeReason.Generic"
                                            }
                                            break
                                        }
                                    }
                                }
                            }
                            i++
                        }
                        pos = idx + prefix.length
                    }
                }
            }

        assertTrue(
            "Found untyped or Generic ViewerNotice emissions in core/src/main/kotlin:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }
}
