package app.linkpoint.viewer.security

import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/** Device capability for biometric or lock-screen device credential confirmation. */
enum class BiometricCapability {
    /** Strong biometric or device credential is enrolled and ready to prompt. */
    AVAILABLE,

    /** Hardware/framework supports authentication, but no biometric or screen lock is enrolled. */
    NONE_ENROLLED,

    /** Device has no biometric/credential hardware or hardware is currently unavailable. */
    NO_HARDWARE,

    /** System security update is required before biometric authentication can be used. */
    SECURITY_UPDATE_REQUIRED,

    /** Authentication status cannot be determined or host Activity is unavailable. */
    UNAVAILABLE,
    ;

    val isAvailable: Boolean
        get() = this == AVAILABLE
}

/** Pure decision returned by [BiometricGatePolicy] before invoking [BiometricPrompt]. */
sealed interface GateDecision {
    /** Gate is disabled or threshold not reached; proceed directly without prompting. */
    data object AllowDirectly : GateDecision

    /** Gate is active and device can authenticate; prompt the user before proceeding. */
    data object RequirePrompt : GateDecision

    /**
     * Gate is active, but the device has no enrolled biometric or device credential available.
     * Callers fall back cleanly instead of dead-ending the user on an unenrolled device.
     */
    data class FallbackUnavailable(val capability: BiometricCapability) : GateDecision

    val shouldProceedWithoutPrompt: Boolean
        get() = this !is RequirePrompt
}

/** Result delivered by [BiometricGate.authenticate]. */
sealed interface BiometricAuthResult {
    data object Succeeded : BiometricAuthResult
    data object Cancelled : BiometricAuthResult
    data class Failed(val errorCode: Int, val message: String) : BiometricAuthResult
    data class NotAvailable(val capability: BiometricCapability) : BiometricAuthResult
}

/**
 * Pure JVM-testable rules for L$ payment confirmation thresholds, saved-account unlock gating,
 * authenticator flags across Android API levels, and unenrolled-hardware fallback behavior.
 */
object BiometricGatePolicy {
    const val DEFAULT_PAYMENT_THRESHOLD_LINDEN = 100
    const val MIN_PAYMENT_THRESHOLD_LINDEN = 0
    const val MAX_PAYMENT_THRESHOLD_LINDEN = 100_000
    val THRESHOLD_PRESETS_LINDEN: List<Int> = listOf(0, 50, 100, 250, 500, 1000)

    /**
     * Returns the supported [BiometricManager.Authenticators] bitmask for [sdkInt].
     *
     * On API 30+ (Android 11+), `BIOMETRIC_STRONG or DEVICE_CREDENTIAL` is supported directly.
     * On API 26–29, AndroidX Biometric 1.1.0 requires `BIOMETRIC_WEAK or DEVICE_CREDENTIAL`
     * (combining `BIOMETRIC_STRONG` with `DEVICE_CREDENTIAL` throws `IllegalArgumentException`
     * below API 30).
     */
    fun allowedAuthenticators(sdkInt: Int = Build.VERSION.SDK_INT): Int = if (sdkInt >= Build.VERSION_CODES.R) {
        BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
    } else {
        BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
    }

    fun clampThreshold(value: Int): Int = value.coerceIn(MIN_PAYMENT_THRESHOLD_LINDEN, MAX_PAYMENT_THRESHOLD_LINDEN)

    fun sanitizeThresholdInput(raw: String): String = raw.filter { it.isDigit() }.take(6)

    fun mapCanAuthenticateResult(statusCode: Int): BiometricCapability = when (statusCode) {
        BiometricManager.BIOMETRIC_SUCCESS -> BiometricCapability.AVAILABLE

        BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> BiometricCapability.NONE_ENROLLED

        BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE,
        BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE,
        BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED,
        -> BiometricCapability.NO_HARDWARE

        BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED -> BiometricCapability.SECURITY_UPDATE_REQUIRED

        else -> BiometricCapability.UNAVAILABLE
    }

    /**
     * Evaluates whether an L$ payment of [amountLinden] should require a biometric/device
     * credential prompt. A threshold of `0` gates every positive payment when [enabled] is true.
     */
    fun evaluatePaymentGate(
        enabled: Boolean,
        amountLinden: Int,
        thresholdLinden: Int,
        capability: BiometricCapability,
    ): GateDecision {
        if (!enabled) return GateDecision.AllowDirectly
        val effectiveThreshold = clampThreshold(thresholdLinden)
        if (amountLinden < effectiveThreshold) return GateDecision.AllowDirectly
        if (!capability.isAvailable) return GateDecision.FallbackUnavailable(capability)
        return GateDecision.RequirePrompt
    }

    /**
     * Evaluates whether unlocking/auto-filling or signing into a saved account backed by
     * `SecretStore` should require a biometric/device credential prompt.
     */
    fun evaluateSavedAccountGate(
        enabled: Boolean,
        hasSavedCredential: Boolean,
        capability: BiometricCapability,
    ): GateDecision {
        if (!enabled || !hasSavedCredential) return GateDecision.AllowDirectly
        if (!capability.isAvailable) return GateDecision.FallbackUnavailable(capability)
        return GateDecision.RequirePrompt
    }

    fun isCancellationErrorCode(errorCode: Int): Boolean = errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
        errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
        errorCode == BiometricPrompt.ERROR_CANCELED
}

/**
 * Android `BiometricPrompt` + `BiometricManager` helper for gating high-trust actions
 * (L$ transfers and `SecretStore`-backed saved account unlock).
 */
object BiometricGate {
    fun capability(context: Context): BiometricCapability = runCatching {
        val manager = BiometricManager.from(context)
        val status = manager.canAuthenticate(BiometricGatePolicy.allowedAuthenticators())
        BiometricGatePolicy.mapCanAuthenticateResult(status)
    }.getOrDefault(BiometricCapability.UNAVAILABLE)

    fun authenticate(
        context: Context,
        title: String,
        subtitle: String,
        onResult: (BiometricAuthResult) -> Unit,
    ) {
        val currentCapability = capability(context)
        if (!currentCapability.isAvailable) {
            onResult(BiometricAuthResult.NotAvailable(currentCapability))
            return
        }
        val activity = context.findFragmentActivity()
        if (activity == null) {
            onResult(BiometricAuthResult.NotAvailable(BiometricCapability.UNAVAILABLE))
            return
        }
        val executor = ContextCompat.getMainExecutor(activity)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                onResult(BiometricAuthResult.Succeeded)
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                if (BiometricGatePolicy.isCancellationErrorCode(errorCode)) {
                    onResult(BiometricAuthResult.Cancelled)
                } else {
                    onResult(BiometricAuthResult.Failed(errorCode, errString.toString()))
                }
            }
        }
        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(BiometricGatePolicy.allowedAuthenticators())
            .setConfirmationRequired(true)
            .build()

        try {
            BiometricPrompt(activity, executor, callback).authenticate(promptInfo)
        } catch (err: Exception) {
            onResult(
                BiometricAuthResult.Failed(
                    errorCode = BiometricPrompt.ERROR_VENDOR,
                    message = err.message ?: "Unable to launch biometric prompt.",
                ),
            )
        }
    }

    private tailrec fun Context.findFragmentActivity(): FragmentActivity? = when (this) {
        is FragmentActivity -> this
        is ContextWrapper -> baseContext.findFragmentActivity()
        else -> null
    }
}
