package app.linkpoint.wear.locale

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import app.linkpoint.wear.data.WearPresenceStore
import java.util.Locale

/**
 * Watch-side helper for applying the per-app BCP-47 language tag synced from the phone over the
 * Wearable Data Layer.
 *
 * - API 33+: updates platform [LocaleManager.applicationLocales] (or clears it with an empty
 *   [LocaleList] when the tag is blank for System default).
 * - API 30-32: wraps contexts via [Context.createConfigurationContext] because `:wear` targets
 *   `minSdk = 30` without `appcompat`.
 */
object WearLocaleHelper {
    fun normalizeTag(raw: String?): String = raw?.trim().orEmpty()

    /**
     * Applies [languageTag] to platform [LocaleManager] on API 33+ (clearing any previous
     * per-app override when blank). Safe no-op on API 30-32 or when [LocaleManager] is absent.
     */
    fun applySyncedLocale(context: Context, languageTag: String) {
        val appContext = context.applicationContext ?: context
        val _ = applySyncedLocaleInternal(
            sdkInt = Build.VERSION.SDK_INT,
            languageTag = languageTag,
            readPlatformTag = { readPlatformLocaleTag(appContext) },
            writePlatformTag = { tag -> writePlatformLocaleTag(appContext, tag) },
        )
    }

    internal fun applySyncedLocaleInternal(
        sdkInt: Int,
        languageTag: String,
        readPlatformTag: () -> String?,
        writePlatformTag: (String) -> Boolean,
    ): Boolean {
        if (sdkInt < Build.VERSION_CODES.TIRAMISU) return false
        val normalized = normalizeTag(languageTag)
        val current = readPlatformTag()?.let(::normalizeTag) ?: return false
        if (current.equals(normalized, ignoreCase = true)) {
            return false
        }
        return writePlatformTag(normalized)
    }

    /**
     * Wraps an Activity base [Context] with the persisted synced language tag on API 30-32.
     * On API 33+, returns [base] unchanged because [LocaleManager] propagates per-app locales
     * natively.
     */
    fun wrapContext(
        base: Context,
        languageTag: String? = null,
    ): Context = wrapContextInternal(
        base = base,
        sdkInt = Build.VERSION.SDK_INT,
        languageTag = languageTag ?: WearPresenceStore.read(base).appLanguageTag,
    )

    internal fun wrapContextInternal(
        base: Context,
        sdkInt: Int,
        languageTag: String,
    ): Context {
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            return base
        }
        return createLocalizedContext(base, languageTag)
    }

    /**
     * Returns a [Context] configured for [languageTag], or [base] when [languageTag] is blank
     * (representing System default).
     */
    fun createLocalizedContext(
        base: Context,
        languageTag: String,
    ): Context {
        val normalized = normalizeTag(languageTag)
        if (normalized.isEmpty()) return base
        val locale = Locale.forLanguageTag(normalized)
        if (locale.language.isEmpty()) return base
        val baseConfig = base.resources?.configuration ?: return base
        val config = Configuration(baseConfig)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        return base.createConfigurationContext(config) ?: base
    }

    private fun readPlatformLocaleTag(context: Context): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        return runCatching {
            val manager = context.getSystemService(LocaleManager::class.java) ?: return null
            val appLocales = manager.applicationLocales
            if (appLocales.isEmpty) "" else appLocales[0]?.toLanguageTag().orEmpty()
        }.getOrNull()
    }

    private fun writePlatformLocaleTag(context: Context, languageTag: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        return runCatching {
            val manager = context.getSystemService(LocaleManager::class.java) ?: return false
            val targetList = if (languageTag.isEmpty()) {
                LocaleList.getEmptyLocaleList()
            } else {
                LocaleList.forLanguageTags(languageTag)
            }
            manager.applicationLocales = targetList
            true
        }.getOrDefault(false)
    }
}
