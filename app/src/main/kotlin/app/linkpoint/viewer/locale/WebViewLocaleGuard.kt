package app.linkpoint.viewer.locale

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.webkit.WebView
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Guards embedded [WebView] instantiation and HTTP requests against per-app locale drift:
 * - On Android 10–12 (API 29–32), Chromium's first-time WebView initialization reloads WebView APK
 *   assets into the process and resets host [Resources] and [Locale.getDefault] back to the system
 *   locale. Because `MainActivity` extends `FragmentActivity` (not `AppCompatActivity`), this guard
 *   reapplies the active [AppLocaleController] locale in-place immediately after first Chromium init.
 * - Builds an `Accept-Language` HTTP header map aligned with [AppLocaleController.activeLocaleTag]
 *   (falling back to [AppLocaleController.resolveSystemLocale] when System default is active).
 */
object WebViewLocaleGuard {
    const val HEADER_ACCEPT_LANGUAGE = "Accept-Language"

    private val firstInitGuarded = AtomicBoolean(false)

    /**
     * Constructs a [WebView] for [context] and, on API 29–32 after first Chromium initialization,
     * reapplies the active [AppLocaleController] locale configuration to [context] and
     * [Locale.getDefault].
     */
    fun createWebView(context: Context): WebView = createWebViewInternal(
        context = context,
        sdkInt = Build.VERSION.SDK_INT,
        storedTagProvider = { AppLocaleController.readStoredTag(it) },
        webViewFactory = { WebView(it) },
    )

    internal fun <T> createWebViewInternal(
        context: Context,
        sdkInt: Int = Build.VERSION.SDK_INT,
        storedTagProvider: (Context) -> String = { AppLocaleController.readStoredTag(it) },
        webViewFactory: (Context) -> T,
    ): T {
        // minSdk is 29 (Android 10), so the lower bound is implicit.
        val shouldGuardFirstInit = sdkInt <= Build.VERSION_CODES.S_V2
        try {
            return webViewFactory(context)
        } finally {
            if (shouldGuardFirstInit && firstInitGuarded.compareAndSet(false, true)) {
                reapplyStoredLocale(context, storedTagProvider)
            }
        }
    }

    /**
     * Builds an HTTP header map containing `Accept-Language` for the active app locale, falling
     * back to [AppLocaleController.resolveSystemLocale] when System default is active.
     */
    fun acceptLanguageHeaders(
        context: Context,
        explicitLanguageTag: String? = null,
    ): Map<String, String> = acceptLanguageHeadersInternal(
        explicitLanguageTag = explicitLanguageTag,
        hasExplicitAppLocale = hasExplicitAppLocaleOverride(context),
        activeLocaleTagProvider = { AppLocaleController.activeLocaleTag(context) },
        systemLocaleProvider = { AppLocaleController.resolveSystemLocale(context) },
    )

    internal fun acceptLanguageHeadersInternal(
        explicitLanguageTag: String? = null,
        hasExplicitAppLocale: Boolean,
        activeLocaleTagProvider: () -> String,
        systemLocaleProvider: () -> Locale,
    ): Map<String, String> {
        val explicit = sanitizeLanguageTags(explicitLanguageTag)
        if (explicit.isNotEmpty()) {
            return mapOf(HEADER_ACCEPT_LANGUAGE to explicit)
        }

        val resolved = if (hasExplicitAppLocale) {
            sanitizeLanguageTags(activeLocaleTagProvider()).ifEmpty {
                sanitizeLanguageTags(systemLocaleProvider().toLanguageTag())
            }
        } else {
            sanitizeLanguageTags(systemLocaleProvider().toLanguageTag()).ifEmpty {
                sanitizeLanguageTags(activeLocaleTagProvider())
            }
        }
        return if (resolved.isNotEmpty()) {
            mapOf(HEADER_ACCEPT_LANGUAGE to resolved)
        } else {
            emptyMap()
        }
    }

    internal fun resetForTest() {
        firstInitGuarded.set(false)
    }

    private fun hasExplicitAppLocaleOverride(context: Context): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        runCatching {
            val lm = context.getSystemService(LocaleManager::class.java)
            lm != null && !lm.applicationLocales.isEmpty
        }.getOrDefault(false)
    } else {
        AppLocaleController.readStoredTag(context).isNotEmpty()
    }

    private fun sanitizeLanguageTags(raw: String?): String = raw
        ?.split(',')
        ?.map { it.trim() }
        ?.filter { it.isNotEmpty() && !it.equals("und", ignoreCase = true) }
        ?.joinToString(",")
        .orEmpty()

    private fun reapplyStoredLocale(
        context: Context,
        storedTagProvider: (Context) -> String,
    ) {
        val normalized = AppLocaleController.normalizeStoredTag(storedTagProvider(context))
        if (normalized.isEmpty()) return
        val locale = AppLanguages.toLocale(normalized)
        Locale.setDefault(locale)
        applyLocaleToResources(context.resources, locale)
        val appResources = context.applicationContext?.resources
        if (appResources != null && appResources !== context.resources) {
            applyLocaleToResources(appResources, locale)
        }
    }

    private fun applyLocaleToResources(resources: Resources?, locale: Locale) {
        if (resources == null) return
        val config = Configuration(resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        updateResourcesConfiguration(resources, config)
    }

    /**
     * In-place configuration update required on API 29–32 after first Chromium WebView
     * initialization because [Context.createConfigurationContext] cannot mutate an existing
     * `FragmentActivity`'s [Resources].
     */
    @Suppress("DEPRECATION")
    private fun updateResourcesConfiguration(resources: Resources, config: Configuration) {
        resources.updateConfiguration(config, resources.displayMetrics)
    }
}
