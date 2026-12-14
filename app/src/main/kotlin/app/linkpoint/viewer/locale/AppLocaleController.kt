package app.linkpoint.viewer.locale

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * Applies the user's chosen app language across API 26–37:
 * - API 33+: delegates to Android's platform [LocaleManager] (`applicationLocales`).
 * - API 26–32: updates [Locale.setDefault] and wraps [MainActivity]'s base context via
 *   [wrapContext] using [Context.createConfigurationContext].
 */
object AppLocaleController {
    @Volatile
    private var initialSystemLocale: Locale = Locale.getDefault()

    /**
     * Reconciles the stored preference tag with platform [LocaleManager] on API 33+.
     * On API 26–32 (or JVM unit tests), returns [AppLanguages.normalizeTag] of [storedTag].
     */
    fun readInitialTag(
        context: Context,
        storedTag: String,
    ): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val manager = runCatching { context.getSystemService(LocaleManager::class.java) }.getOrNull()
            if (manager != null) {
                val appLocales = manager.applicationLocales
                return if (appLocales.isEmpty) {
                    val normalizedStored = AppLanguages.normalizeTag(storedTag)
                    if (normalizedStored.isNotEmpty()) {
                        // Migrate a previously persisted tag into platform LocaleManager.
                        val _ = runCatching {
                            manager.applicationLocales = LocaleList.forLanguageTags(normalizedStored)
                        }
                    }
                    normalizedStored
                } else {
                    val rawTag = appLocales[0]?.toLanguageTag().orEmpty()
                    val normalized = AppLanguages.normalizeTag(rawTag)
                    if (normalized.isNotEmpty() && !rawTag.equals(normalized, ignoreCase = true)) {
                        // Migrate legacy tags (e.g. pt, zh-Hans) to canonical region-qualified tags.
                        val _ = runCatching {
                            manager.applicationLocales = LocaleList.forLanguageTags(normalized)
                        }
                    }
                    normalized
                }
            }
        }
        return AppLanguages.normalizeTag(storedTag)
    }

    /**
     * Applies [languageTag] (or empty string for System default) immediately.
     */
    fun applyAppLocale(
        context: Context,
        languageTag: String,
    ) {
        val normalized = AppLanguages.normalizeTag(languageTag)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val manager = runCatching { context.getSystemService(LocaleManager::class.java) }.getOrNull()
            if (manager != null) {
                val targetList = if (normalized.isEmpty()) {
                    LocaleList.getEmptyLocaleList()
                } else {
                    LocaleList.forLanguageTags(normalized)
                }
                val _ = runCatching { manager.applicationLocales = targetList }
                return
            }
        }
        val targetLocale = if (normalized.isEmpty()) {
            initialSystemLocale
        } else {
            AppLanguages.toLocale(normalized)
        }
        Locale.setDefault(targetLocale)
    }

    /**
     * Wraps an Activity base [Context] with the chosen locale and layout direction on API 26–32.
     * On API 33+, returns [base] unchanged because [LocaleManager] manages configuration natively.
     */
    fun wrapContext(
        base: Context,
        languageTag: String,
    ): Context {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return base
        }
        return createLocalizedContext(base, languageTag)
    }

    /**
     * Returns a [Context] configured for [languageTag], or [base] when [languageTag] is blank.
     */
    fun createLocalizedContext(
        base: Context,
        languageTag: String,
    ): Context {
        val normalized = AppLanguages.normalizeTag(languageTag)
        if (normalized.isEmpty()) return base
        val locale = AppLanguages.toLocale(normalized)
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        return base.createConfigurationContext(config)
    }
}
