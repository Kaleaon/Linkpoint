package app.linkpoint.viewer.security

import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BiometricGatePolicyTest {

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    @Test
    fun paymentGateRespectsOptInFlagAndThresholdBoundaries() {
        // Opt-in disabled: never prompts even for large transfers
        assertEquals(
            GateDecision.AllowDirectly,
            BiometricGatePolicy.evaluatePaymentGate(
                enabled = false,
                amountLinden = 5_000,
                thresholdLinden = 100,
                capability = BiometricCapability.AVAILABLE,
            ),
        )

        // Below default threshold (L$ 100): allows directly
        val below = BiometricGatePolicy.evaluatePaymentGate(
            enabled = true,
            amountLinden = 99,
            thresholdLinden = BiometricGatePolicy.DEFAULT_PAYMENT_THRESHOLD_LINDEN,
            capability = BiometricCapability.AVAILABLE,
        )
        assertEquals(GateDecision.AllowDirectly, below)
        assertTrue(below.shouldProceedWithoutPrompt)

        // At threshold (L$ 100): requires prompt
        val atThreshold = BiometricGatePolicy.evaluatePaymentGate(
            enabled = true,
            amountLinden = 100,
            thresholdLinden = BiometricGatePolicy.DEFAULT_PAYMENT_THRESHOLD_LINDEN,
            capability = BiometricCapability.AVAILABLE,
        )
        assertEquals(GateDecision.RequirePrompt, atThreshold)
        assertFalse(atThreshold.shouldProceedWithoutPrompt)

        // Above threshold (L$ 250): requires prompt
        assertEquals(
            GateDecision.RequirePrompt,
            BiometricGatePolicy.evaluatePaymentGate(
                enabled = true,
                amountLinden = 250,
                thresholdLinden = 100,
                capability = BiometricCapability.AVAILABLE,
            ),
        )

        // Zero threshold gates every positive transfer (including L$ 1)
        assertEquals(
            GateDecision.RequirePrompt,
            BiometricGatePolicy.evaluatePaymentGate(
                enabled = true,
                amountLinden = 1,
                thresholdLinden = 0,
                capability = BiometricCapability.AVAILABLE,
            ),
        )
    }

    @Test
    fun paymentGateFallsBackCleanlyWhenNoBiometricHardwareOrEnrollmentExists() {
        val unavailableStates = listOf(
            BiometricCapability.NONE_ENROLLED,
            BiometricCapability.NO_HARDWARE,
            BiometricCapability.SECURITY_UPDATE_REQUIRED,
            BiometricCapability.UNAVAILABLE,
        )
        for (capability in unavailableStates) {
            val decision = BiometricGatePolicy.evaluatePaymentGate(
                enabled = true,
                amountLinden = 500,
                thresholdLinden = 100,
                capability = capability,
            )
            assertEquals(GateDecision.FallbackUnavailable(capability), decision)
            assertTrue(
                "Unenrolled/unavailable capability $capability must fall back without dead-ending",
                decision.shouldProceedWithoutPrompt,
            )
        }
    }

    @Test
    fun savedAccountGateRequiresPromptOnlyWhenEnabledCredentialStoredAndHardwareReady() {
        assertEquals(
            GateDecision.AllowDirectly,
            BiometricGatePolicy.evaluateSavedAccountGate(
                enabled = false,
                hasSavedCredential = true,
                capability = BiometricCapability.AVAILABLE,
            ),
        )
        assertEquals(
            GateDecision.AllowDirectly,
            BiometricGatePolicy.evaluateSavedAccountGate(
                enabled = true,
                hasSavedCredential = false,
                capability = BiometricCapability.AVAILABLE,
            ),
        )
        val requirePrompt = BiometricGatePolicy.evaluateSavedAccountGate(
            enabled = true,
            hasSavedCredential = true,
            capability = BiometricCapability.AVAILABLE,
        )
        assertEquals(GateDecision.RequirePrompt, requirePrompt)
        assertFalse(requirePrompt.shouldProceedWithoutPrompt)

        val noEnrollment = BiometricGatePolicy.evaluateSavedAccountGate(
            enabled = true,
            hasSavedCredential = true,
            capability = BiometricCapability.NONE_ENROLLED,
        )
        assertEquals(GateDecision.FallbackUnavailable(BiometricCapability.NONE_ENROLLED), noEnrollment)
        assertTrue(noEnrollment.shouldProceedWithoutPrompt)
        assertTrue(
            "Unavailable authentication must fail closed for saved-credential release",
            noEnrollment.blocksCredentialRelease,
        )

        val noHardware = BiometricGatePolicy.evaluateSavedAccountGate(
            enabled = true,
            hasSavedCredential = true,
            capability = BiometricCapability.NO_HARDWARE,
        )
        assertEquals(GateDecision.FallbackUnavailable(BiometricCapability.NO_HARDWARE), noHardware)
        assertTrue(noHardware.shouldProceedWithoutPrompt)
        assertTrue(noHardware.blocksCredentialRelease)
        assertTrue(requirePrompt.blocksCredentialRelease)
        assertFalse(GateDecision.AllowDirectly.blocksCredentialRelease)
    }

    @Test
    fun thresholdClampingAndSanitizationEnforceBounds() {
        assertEquals(0, BiometricGatePolicy.clampThreshold(-50))
        assertEquals(0, BiometricGatePolicy.clampThreshold(0))
        assertEquals(250, BiometricGatePolicy.clampThreshold(250))
        assertEquals(
            BiometricGatePolicy.MAX_PAYMENT_THRESHOLD_LINDEN,
            BiometricGatePolicy.clampThreshold(999_999),
        )
        assertEquals("100", BiometricGatePolicy.sanitizeThresholdInput("L$ 100"))
        assertEquals("123456", BiometricGatePolicy.sanitizeThresholdInput("123456789"))
        assertEquals("", BiometricGatePolicy.sanitizeThresholdInput("abc"))
    }

    @Test
    fun canAuthenticateStatusCodesMapToExpectedCapabilities() {
        assertEquals(
            BiometricCapability.AVAILABLE,
            BiometricGatePolicy.mapCanAuthenticateResult(BiometricManager.BIOMETRIC_SUCCESS),
        )
        assertTrue(BiometricCapability.AVAILABLE.isAvailable)

        assertEquals(
            BiometricCapability.NONE_ENROLLED,
            BiometricGatePolicy.mapCanAuthenticateResult(BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED),
        )
        assertFalse(BiometricCapability.NONE_ENROLLED.isAvailable)

        assertEquals(
            BiometricCapability.NO_HARDWARE,
            BiometricGatePolicy.mapCanAuthenticateResult(BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE),
        )
        assertEquals(
            BiometricCapability.NO_HARDWARE,
            BiometricGatePolicy.mapCanAuthenticateResult(BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE),
        )
        assertEquals(
            BiometricCapability.NO_HARDWARE,
            BiometricGatePolicy.mapCanAuthenticateResult(BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED),
        )
        assertEquals(
            BiometricCapability.SECURITY_UPDATE_REQUIRED,
            BiometricGatePolicy.mapCanAuthenticateResult(BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED),
        )
        assertEquals(
            BiometricCapability.UNAVAILABLE,
            BiometricGatePolicy.mapCanAuthenticateResult(BiometricManager.BIOMETRIC_STATUS_UNKNOWN),
        )
    }

    @Test
    fun allowedAuthenticatorsSelectStrongOnApi30PlusAndWeakFallbackBelowApi30() {
        assertEquals(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            BiometricGatePolicy.allowedAuthenticators(Build.VERSION_CODES.R),
        )
        assertEquals(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            BiometricGatePolicy.allowedAuthenticators(37),
        )
        assertEquals(
            BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            BiometricGatePolicy.allowedAuthenticators(Build.VERSION_CODES.Q),
        )
        assertEquals(
            BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            BiometricGatePolicy.allowedAuthenticators(Build.VERSION_CODES.O),
        )
    }

    @Test
    fun cancellationErrorCodesAreRecognizedSeparatelyFromFailures() {
        assertTrue(BiometricGatePolicy.isCancellationErrorCode(BiometricPrompt.ERROR_USER_CANCELED))
        assertTrue(BiometricGatePolicy.isCancellationErrorCode(BiometricPrompt.ERROR_NEGATIVE_BUTTON))
        assertTrue(BiometricGatePolicy.isCancellationErrorCode(BiometricPrompt.ERROR_CANCELED))
        assertFalse(BiometricGatePolicy.isCancellationErrorCode(BiometricPrompt.ERROR_LOCKOUT))
        assertFalse(BiometricGatePolicy.isCancellationErrorCode(BiometricPrompt.ERROR_HW_UNAVAILABLE))
    }

    @Test
    fun failureReasonMapsErrorCodesToLocalizedCategories() {
        assertEquals(
            BiometricUnlockFailureReason.LOCKOUT,
            BiometricGatePolicy.failureReasonFor(BiometricPrompt.ERROR_LOCKOUT),
        )
        assertEquals(
            BiometricUnlockFailureReason.LOCKOUT,
            BiometricGatePolicy.failureReasonFor(BiometricPrompt.ERROR_LOCKOUT_PERMANENT),
        )
        assertEquals(
            BiometricUnlockFailureReason.TIMEOUT,
            BiometricGatePolicy.failureReasonFor(BiometricPrompt.ERROR_TIMEOUT),
        )
        for (code in listOf(
            BiometricPrompt.ERROR_HW_UNAVAILABLE,
            BiometricPrompt.ERROR_HW_NOT_PRESENT,
            BiometricPrompt.ERROR_NO_BIOMETRICS,
            BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL,
            BiometricPrompt.ERROR_SECURITY_UPDATE_REQUIRED,
        )) {
            assertEquals(
                BiometricUnlockFailureReason.HARDWARE_UNAVAILABLE,
                BiometricGatePolicy.failureReasonFor(code),
            )
        }
        // Vendor/unknown/absent codes never surface raw errString text.
        assertEquals(
            BiometricUnlockFailureReason.GENERIC,
            BiometricGatePolicy.failureReasonFor(BiometricPrompt.ERROR_VENDOR),
        )
        assertEquals(
            BiometricUnlockFailureReason.GENERIC,
            BiometricGatePolicy.failureReasonFor(null),
        )
    }

    @Test
    fun biometricGateIsWiredAcrossActivityPaymentsLoginAltSwitcherAndSettings() {
        val mainActivitySrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/MainActivity.kt").readText()
        assertTrue("MainActivity must extend FragmentActivity for BiometricPrompt", mainActivitySrc.contains("FragmentActivity()"))

        val paymentModalSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/LindenPaymentModal.kt").readText()
        assertTrue(
            "LindenPaymentModal must evaluate BiometricGatePolicy.evaluatePaymentGate",
            paymentModalSrc.contains("BiometricGatePolicy.evaluatePaymentGate("),
        )
        assertTrue(
            "LindenPaymentModal must invoke BiometricGate.authenticate",
            paymentModalSrc.contains("BiometricGate.authenticate("),
        )

        val loginSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/LoginScreen.kt").readText()
        assertTrue(
            "LoginScreen must evaluate BiometricGatePolicy.evaluateSavedAccountGate",
            loginSrc.contains("BiometricGatePolicy.evaluateSavedAccountGate("),
        )
        assertTrue(
            "LoginScreen must invoke BiometricGate.authenticate",
            loginSrc.contains("BiometricGate.authenticate("),
        )

        val presenceSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/PresenceAndLogsUi.kt").readText()
        assertTrue(
            "PresenceAndLogsUi must gate alt-account switch behind BiometricGate",
            presenceSrc.contains("BiometricGatePolicy.evaluateSavedAccountGate(") &&
                presenceSrc.contains("BiometricGate.authenticate("),
        )

        val settingsSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/SettingsScreen.kt").readText()
        assertTrue(settingsSrc.contains("settings_security_panel"))
        assertTrue(settingsSrc.contains("settings_biometric_payment_toggle"))
        assertTrue(settingsSrc.contains("settings_biometric_account_unlock_toggle"))
    }
}
