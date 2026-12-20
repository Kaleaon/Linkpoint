package app.linkpoint.viewer.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import app.linkpoint.core.diagnostics.BugReport
import app.linkpoint.core.diagnostics.BugReportSeverity
import app.linkpoint.core.diagnostics.BugReportStatus
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.core.tools.SlurlDestination
import app.linkpoint.core.tools.SlurlParser
import app.linkpoint.viewer.LoginUi
import app.linkpoint.viewer.R
import app.linkpoint.viewer.data.CachedFavoriteLandmark
import app.linkpoint.viewer.data.SavedAccountProfile
import kotlin.math.roundToInt

/**
 * Pure decision helper governing when the post-crash GitHub bug report popup should be
 * automatically presented on [LoginScreen].
 */
internal object LoginCrashPromptLogic {
    fun shouldShowPostCrashPopup(
        pendingCrash: BugReport?,
        isLoginWorking: Boolean = false,
        isOverlayOpen: Boolean = false,
    ): Boolean {
        val crash = pendingCrash ?: return false
        if (isLoginWorking || isOverlayOpen) return false
        val isCrashSeverity = crash.severity == BugReportSeverity.FATAL_CRASH ||
            crash.severity == BugReportSeverity.NATIVE_OR_ANR
        if (!isCrashSeverity) return false
        if (crash.reviewed) return false
        if (crash.status == BugReportStatus.DISMISSED || crash.status == BugReportStatus.SENT) return false
        return true
    }
}

internal object LoginCredentialInputDefaults {
    val usernameKeyboardOptions: KeyboardOptions = KeyboardOptions(
        keyboardType = KeyboardType.Text,
        autoCorrectEnabled = false,
        imeAction = ImeAction.Next,
    )

    fun passwordKeyboardOptions(hasMfaField: Boolean): KeyboardOptions = KeyboardOptions(
        keyboardType = KeyboardType.Password,
        autoCorrectEnabled = false,
        imeAction = if (hasMfaField) ImeAction.Next else ImeAction.Done,
    )

    val mfaKeyboardOptions: KeyboardOptions = KeyboardOptions(
        keyboardType = KeyboardType.NumberPassword,
        autoCorrectEnabled = false,
        imeAction = ImeAction.Done,
    )
}

/**
 * Typed string-resource descriptor for login submit validation blockers on [LoginScreen].
 */
internal data class LoginSubmitBlocker(
    @param:StringRes val messageRes: Int,
    val formatArg: String? = null,
)

/**
 * Pure decision helper for MFA field visibility, input filtering, and login submit gating
 * on [LoginScreen].
 */
internal object LoginMfaUiLogic {
    fun requiresTermsAcceptance(gridKey: String): Boolean = gridKey != Grid.LOCAL.key

    fun isPasswordOptional(gridKey: String): Boolean = gridKey == Grid.LOCAL.key

    fun shouldShowMfaField(ui: LoginUi, gridKey: String, currentMfaInput: String): Boolean = ui is LoginUi.NeedsMfa || currentMfaInput.isNotEmpty()

    fun filterMfaInput(raw: String): String = raw.filter { it.isLetterOrDigit() || it == ' ' || it == '-' }.take(32)

    fun submitBlockerReason(
        ui: LoginUi,
        gridLabel: String = "",
        name: String,
        password: String,
        tosAccepted: Boolean,
        customStartMode: Boolean,
        hasSelectedDestination: Boolean,
        mfaInput: String,
        requiresTos: Boolean = true,
        passwordOptional: Boolean = false,
    ): LoginSubmitBlocker? = when {
        ui is LoginUi.Working -> LoginSubmitBlocker(R.string.shell_login_blocker_signing_in)

        name.isBlank() && !passwordOptional && password.isEmpty() ->
            LoginSubmitBlocker(R.string.shell_login_blocker_enter_name_and_password)

        name.isBlank() -> LoginSubmitBlocker(R.string.shell_login_blocker_enter_name)

        !passwordOptional && password.isEmpty() -> LoginSubmitBlocker(R.string.shell_login_blocker_enter_password)

        customStartMode && !hasSelectedDestination ->
            LoginSubmitBlocker(R.string.shell_login_blocker_invalid_start_location)

        ui is LoginUi.NeedsMfa && LoginClient.sanitizeMfaToken(mfaInput).isEmpty() ->
            LoginSubmitBlocker(R.string.shell_login_blocker_enter_mfa_code)

        requiresTos && !tosAccepted ->
            if (gridLabel.isNotBlank()) {
                LoginSubmitBlocker(R.string.shell_login_blocker_accept_grid_tos, gridLabel)
            } else {
                LoginSubmitBlocker(R.string.shell_login_blocker_accept_tos)
            }

        else -> null
    }

    fun canSubmitLogin(
        ui: LoginUi,
        name: String,
        password: String,
        tosAccepted: Boolean,
        customStartMode: Boolean,
        hasSelectedDestination: Boolean,
        mfaInput: String,
        requiresTos: Boolean = true,
        passwordOptional: Boolean = false,
    ): Boolean = submitBlockerReason(
        ui = ui,
        name = name,
        password = password,
        tosAccepted = tosAccepted,
        customStartMode = customStartMode,
        hasSelectedDestination = hasSelectedDestination,
        mfaInput = mfaInput,
        requiresTos = requiresTos,
        passwordOptional = passwordOptional,
    ) == null
}

/**
 * Pure decision helper for login recovery and account-management links on [LoginScreen].
 */
internal object LoginRecoveryUiLogic {
    private val RESET_PASSWORD_FAILURE_CODES = setOf("bad_credentials", "login_failed")

    fun sanitizedUrl(raw: String): String? = LoginClient.sanitizeOptionalHttpUrl(raw).takeIf { it.isNotEmpty() }

    fun registerUrl(grid: Grid): String? = sanitizedUrl(grid.registerUrl)

    fun passwordUrl(grid: Grid): String? = sanitizedUrl(grid.passwordUrl)

    fun helpUrl(grid: Grid): String? = sanitizedUrl(grid.helpUrl)

    fun shouldShowResetPassword(ui: LoginUi, grid: Grid): Boolean = ui is LoginUi.Failed &&
        ui.code in RESET_PASSWORD_FAILURE_CODES &&
        passwordUrl(grid) != null

    fun shouldShowHelpInError(ui: LoginUi, grid: Grid): Boolean = ui is LoginUi.Failed && helpUrl(grid) != null

    fun shouldShowAlreadyLoggedInRetry(ui: LoginUi): Boolean = ui is LoginUi.Failed && ui.code == "already_logged_in"
}

internal enum class StartSelectionKind {
    LAST,
    HOME,
    FAVORITE,
    RECENT,
    CUSTOM,
}

internal data class LoginStartOption(
    val title: String,
    val subtitle: String,
    val startUri: String,
    val destination: SlurlDestination,
)

/**
 * Pure formatting and state-mapping helpers for the `Start at` login dropdown, covering
 * per-account cached favorites, per-grid recent teleports, and custom SLurl fallback.
 */
internal object LoginStartSelectorLogic {
    const val MAX_DROPDOWN_RECENT_LOCATIONS = 10

    fun favoriteToOption(landmark: CachedFavoriteLandmark): LoginStartOption? {
        val name = landmark.name.trim()
        val region = landmark.regionName.trim()
        if (name.isEmpty() || region.isEmpty()) return null
        val x = landmark.x.coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
        val y = landmark.y.coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
        val z = landmark.z.coerceIn(SlurlParser.MIN_Z, SlurlParser.MAX_Z)
        val dest = SlurlDestination(region = region, x = x, y = y, z = z)
        val uri = runCatching { dest.toStartLocationUri() }.getOrNull() ?: return null
        return LoginStartOption(
            title = name,
            subtitle = dest.toDisplayLabel(),
            startUri = uri,
            destination = dest,
        )
    }

    fun recentToOption(entry: TeleportHistoryEntry): LoginStartOption? {
        val region = entry.regionName.trim()
        if (region.isEmpty()) return null
        val x = entry.x.roundToInt().coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
        val y = entry.y.roundToInt().coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
        val z = entry.z.roundToInt().coerceIn(SlurlParser.MIN_Z, SlurlParser.MAX_Z)
        val dest = SlurlDestination(region = region, x = x, y = y, z = z)
        val uri = runCatching { dest.toStartLocationUri() }.getOrNull() ?: return null
        return LoginStartOption(
            title = region,
            subtitle = dest.toDisplayLabel(),
            startUri = uri,
            destination = dest,
        )
    }

    fun buildFavoriteOptions(landmarks: List<CachedFavoriteLandmark>): List<LoginStartOption> = landmarks.mapNotNull(::favoriteToOption)

    fun buildRecentOptions(
        entries: List<TeleportHistoryEntry>,
        maxEntries: Int = MAX_DROPDOWN_RECENT_LOCATIONS,
    ): List<LoginStartOption> = entries
        .asSequence()
        .mapNotNull(::recentToOption)
        .distinctBy { it.startUri.lowercase() }
        .take(maxEntries)
        .toList()

    fun normalizedUriOrNull(start: String): String? {
        if (!start.trim().startsWith("uri:", ignoreCase = true)) return null
        return runCatching { LoginClient.normalizeStart(start) }.getOrNull()
    }

    fun matchFavorite(start: String, favorites: List<LoginStartOption>): LoginStartOption? {
        val normalized = normalizedUriOrNull(start) ?: return null
        return favorites.firstOrNull { it.startUri.equals(normalized, ignoreCase = true) }
    }

    fun matchRecent(start: String, recents: List<LoginStartOption>): LoginStartOption? {
        val normalized = normalizedUriOrNull(start) ?: return null
        return recents.firstOrNull { it.startUri.equals(normalized, ignoreCase = true) }
    }

    fun resolveSelectionKind(
        start: String,
        customStartMode: Boolean,
        selectedFavoriteName: String?,
        favorites: List<LoginStartOption>,
        recents: List<LoginStartOption>,
    ): StartSelectionKind = when {
        customStartMode -> StartSelectionKind.CUSTOM
        start == "home" -> StartSelectionKind.HOME
        !start.startsWith("uri:", ignoreCase = true) -> StartSelectionKind.LAST
        !selectedFavoriteName.isNullOrBlank() || matchFavorite(start, favorites) != null -> StartSelectionKind.FAVORITE
        matchRecent(start, recents) != null -> StartSelectionKind.RECENT
        else -> StartSelectionKind.CUSTOM
    }

    fun resolveStartLabel(
        start: String,
        customStartMode: Boolean,
        selectedDest: SlurlDestination?,
        selectedFavoriteName: String?,
        favorites: List<LoginStartOption>,
        recents: List<LoginStartOption>,
        context: android.content.Context? = null,
    ): String {
        if (customStartMode) {
            return selectedDest?.toDisplayLabel()
                ?: context?.getString(app.linkpoint.viewer.R.string.shell_login_start_custom_placeholder)
                ?: "Custom region or SLurl"
        }
        if (start == "home") return context?.getString(app.linkpoint.viewer.R.string.shell_login_home) ?: "Home"
        if (start.startsWith("uri:", ignoreCase = true)) {
            if (!selectedFavoriteName.isNullOrBlank()) return selectedFavoriteName
            matchFavorite(start, favorites)?.let { return it.title }
            matchRecent(start, recents)?.let { return it.subtitle }
            selectedDest?.let { return it.toDisplayLabel() }
            return "Region: " + start.removePrefix("uri:").replace("&", " ")
        }
        return selectedDest?.toDisplayLabel()
            ?: context?.getString(app.linkpoint.viewer.R.string.shell_login_last_location)
            ?: "Last location"
    }
}

internal data class LoginSavedAccountFormState(
    val gridKey: String,
    val name: String,
    val password: String,
    val passwordVisible: Boolean,
    val passwordEditedManually: Boolean,
    val mfa: String,
    val start: String,
    val customStartMode: Boolean,
    val customStartInput: String,
    val selectedFavoriteName: String?,
    val selectedDest: SlurlDestination?,
    val unlockedAccountKey: String?,
    val hasSavedPasswordForAccount: Boolean,
    val biometricUnlockError: String?,
)

internal data class LoginSavedAccountRemovalResult(
    val formState: LoginSavedAccountFormState,
    val matchedActiveForm: Boolean,
    val shouldClearRememberedName: Boolean,
    val shouldClearLoginFormDraft: Boolean,
    val shouldClearLoginPrompt: Boolean,
)

/**
 * Pure helper for matching a removed [SavedAccountProfile] against the active [LoginScreen]
 * form and resetting stale credentials, biometric unlock state, and cached favorite selection.
 */
internal object LoginSavedAccountRemovalLogic {
    fun matchesAccount(
        gridKey: String,
        residentName: String,
        profile: SavedAccountProfile,
    ): Boolean = gridKey.trim().equals(profile.gridKey.trim(), ignoreCase = true) &&
        residentName.trim().equals(profile.residentName.trim(), ignoreCase = true)

    fun matchesAccountKey(
        accountKey: String?,
        profile: SavedAccountProfile,
    ): Boolean {
        val raw = accountKey ?: return false
        val sep = raw.indexOf('|')
        if (sep < 0) return false
        val keyGrid = raw.substring(0, sep)
        val keyName = raw.substring(sep + 1)
        return matchesAccount(keyGrid, keyName, profile)
    }

    fun applyRemoval(
        state: LoginSavedAccountFormState,
        removedProfile: SavedAccountProfile,
        prefsGridKey: String = state.gridKey,
        prefsRememberedName: String = "",
    ): LoginSavedAccountRemovalResult {
        val matchedActive = matchesAccount(state.gridKey, state.name, removedProfile)
        val matchedUnlocked = matchesAccountKey(state.unlockedAccountKey, removedProfile)
        val matchedRemembered = matchesAccount(prefsGridKey, prefsRememberedName, removedProfile)
        val updatedState = if (matchedActive) {
            state.copy(
                name = "",
                password = "",
                passwordVisible = false,
                passwordEditedManually = false,
                mfa = "",
                start = "last",
                customStartMode = false,
                customStartInput = "",
                selectedFavoriteName = null,
                selectedDest = null,
                unlockedAccountKey = null,
                hasSavedPasswordForAccount = false,
                biometricUnlockError = null,
            )
        } else if (matchedUnlocked) {
            state.copy(unlockedAccountKey = null)
        } else {
            state
        }
        return LoginSavedAccountRemovalResult(
            formState = updatedState,
            matchedActiveForm = matchedActive,
            shouldClearRememberedName = matchedActive || matchedRemembered,
            shouldClearLoginFormDraft = matchedActive,
            shouldClearLoginPrompt = matchedActive,
        )
    }
}

internal fun resolveRestoredDestination(
    customStartMode: Boolean,
    customStartInput: String,
    start: String,
): SlurlDestination? = when {
    customStartMode -> SlurlParser.parse(customStartInput)
    start.startsWith("uri:", ignoreCase = true) -> SlurlParser.parse(start)
    else -> null
}
