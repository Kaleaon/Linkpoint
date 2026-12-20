package app.linkpoint.viewer

import android.content.Context
import android.os.Build
import app.linkpoint.viewer.locale.AppLocaleController

/**
 * Shared helper that wraps any Android [Context] with the active per-app locale without
 * requiring `androidx.appcompat` or migrating [MainActivity] away from `FragmentActivity`
 * or [BubbleChatActivity] away from `ComponentActivity`.
 *
 * Delegates all locale reads, writes, platform reconciliation, and context wrapping to
 * [AppLocaleController] backed canonically by `Prefs.KEY_APP_LANGUAGE_TAG`.
 */
object LocalizedContextProvider {
    /**
     * Wraps [context] with the stored per-app locale on API 26–32, or returns [context]
     * unchanged on API 33+ where the platform `LocaleManager` already propagates per-app locales.
     */
    fun wrap(context: Context): Context = AppLocaleController.wrapContext(context)

    /**
     * Resolves the active locale tag string for [context] (used for locale-change detection and
     * notification channel re-registration).
     */
    fun activeLocaleTag(context: Context): String = AppLocaleController.activeLocaleTag(context)

    /**
     * Persists a new in-app locale selection through [AppLocaleController] and coordinates
     * [LocaleRefreshCoordinator.refresh] so notification channels, active foreground notifications,
     * the Glance widget, and Quick Settings tiles update with the new locale.
     *
     * Pass `null` or a blank string to revert to the system default language.
     */
    fun setAppLocale(context: Context, languageTags: String?) {
        AppLocaleController.setAppLocale(context, languageTags)
    }

    /** Reads the stored canonical app locale tag (empty string means follow system default). */
    fun readStoredLocaleTags(context: Context): String = AppLocaleController.readStoredTag(context)

    internal fun normalizeLanguageTags(raw: String?): String = raw
        ?.split(',')
        ?.map { it.trim() }
        ?.filter { it.isNotEmpty() }
        ?.joinToString(",")
        .orEmpty()

    internal fun wrapInternal(
        context: Context,
        sdkInt: Int,
        storedLocaleTagsProvider: () -> String,
        createConfigContext: (Context, String) -> Context,
    ): Context {
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            // Android 13+ delegates per-app locale propagation to system LocaleManager without
            // manual Configuration overrides.
            return context
        }
        val storedTags = normalizeLanguageTags(storedLocaleTagsProvider())
        if (storedTags.isEmpty()) return context
        return runCatching { createConfigContext(context, storedTags) }.getOrDefault(context)
    }

    internal fun activeLocaleTagInternal(
        sdkInt: Int,
        systemLocaleManagerTagsProvider: () -> String,
        storedLocaleTagsProvider: () -> String,
        contextConfigTagsProvider: () -> String,
        defaultLocaleTagProvider: () -> String,
    ): String {
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            val managerTags = normalizeLanguageTags(systemLocaleManagerTagsProvider())
            if (managerTags.isNotEmpty()) return managerTags
        } else {
            val storedTags = normalizeLanguageTags(storedLocaleTagsProvider())
            if (storedTags.isNotEmpty()) return storedTags
        }
        val configTags = normalizeLanguageTags(contextConfigTagsProvider())
        if (configTags.isNotEmpty()) return configTags
        return normalizeLanguageTags(defaultLocaleTagProvider()).ifEmpty { "und" }
    }
}
