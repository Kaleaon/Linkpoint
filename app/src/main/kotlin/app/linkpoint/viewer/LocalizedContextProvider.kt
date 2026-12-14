package app.linkpoint.viewer

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import app.linkpoint.viewer.data.Prefs
import java.util.Locale

/**
 * Shared helper that wraps any Android [Context] with the active per-app locale without
 * requiring `androidx.appcompat` or migrating [MainActivity] away from `ComponentActivity`.
 *
 * - On Android 8–12 (API 26–32), reads the stored app locale tags from [Prefs] and applies them
 *   via [Context.createConfigurationContext] with a [LocaleList].
 * - On Android 13+ (API 33+), delegates to system [LocaleManager] and reads the active per-app
 *   locale without manual configuration overrides.
 */
object LocalizedContextProvider {
    private const val PREFS_NAME = "linkpoint"

    /**
     * Wraps [context] with the stored per-app locale on API 26–32, or returns [context]
     * unchanged on API 33+ where the platform [LocaleManager] already propagates per-app locales.
     */
    fun wrap(context: Context): Context = wrapInternal(
        context = context,
        sdkInt = Build.VERSION.SDK_INT,
        storedLocaleTagsProvider = { readStoredLocaleTags(context) },
        createConfigContext = { base, tags ->
            val localeList = LocaleList.forLanguageTags(tags)
            if (localeList.isEmpty) {
                base
            } else {
                val baseConfig = base.resources?.configuration ?: return@wrapInternal base
                val config = Configuration(baseConfig).apply {
                    setLocales(localeList)
                }
                base.createConfigurationContext(config) ?: base
            }
        },
    )

    /**
     * Resolves the active locale tag string for [context] (used for locale-change detection and
     * notification channel re-registration).
     */
    fun activeLocaleTag(context: Context): String = activeLocaleTagInternal(
        sdkInt = Build.VERSION.SDK_INT,
        systemLocaleManagerTagsProvider = { readLocaleManagerTags(context) },
        storedLocaleTagsProvider = { readStoredLocaleTags(context) },
        contextConfigTagsProvider = { readContextConfigTags(context) },
        defaultLocaleTagProvider = { Locale.getDefault().toLanguageTag() },
    )

    /**
     * Persists a new in-app locale selection and triggers [LocaleRefreshCoordinator.refresh]
     * so notification channels, active foreground notifications, the Glance widget, and
     * Quick Settings tiles update immediately.
     *
     * Pass `null` or a blank string to revert to the system default language.
     */
    fun setAppLocale(context: Context, languageTags: String?) {
        val normalized = normalizeLanguageTags(languageTags)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val _ = runCatching {
                val lm = context.getSystemService(LocaleManager::class.java)
                lm?.applicationLocales = if (normalized.isEmpty()) {
                    LocaleList.getEmptyLocaleList()
                } else {
                    LocaleList.forLanguageTags(normalized)
                }
            }
        }
        val _ = runCatching {
            Prefs(context.applicationContext ?: context).appLocaleTags = normalized
        }
        LocaleRefreshCoordinator.refresh(context)
    }

    /** Reads the stored app locale tags (empty string means follow system default). */
    fun readStoredLocaleTags(context: Context): String = runCatching {
        val sp = (context.applicationContext ?: context)
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        normalizeLanguageTags(sp?.getString(Prefs.KEY_APP_LOCALE_TAGS, ""))
    }.getOrDefault("")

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

    private fun readLocaleManagerTags(context: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return ""
        return runCatching {
            val lm = context.getSystemService(LocaleManager::class.java)
            lm?.applicationLocales?.toLanguageTags().orEmpty()
        }.getOrDefault("")
    }

    private fun readContextConfigTags(context: Context): String = runCatching {
        context.resources?.configuration?.locales?.toLanguageTags().orEmpty()
    }.getOrDefault("")
}
