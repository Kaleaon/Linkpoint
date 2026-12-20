# Chromium Android WebView `pref_store` Test Fixture

- **Fixture file**: `chromium_android_webview_pref_store.json`
- **WebView provider package**: `com.google.android.webview` (Chromium Android WebView `JsonPrefStore` at `app_webview/pref_store`)
- **AndroidX WebKit library version**: `1.18.0` (`androidx.webkit:webkit`, `WebViewFeature.MULTI_PROFILE` / `ProfileStore`)
- **Chromium source schema reference**:
  - `android_webview/browser/aw_browser_context_store.h` (`prefs::kProfileListPref = "profile.list"`, `prefs::kProfileCounterPref = "profile.counter"`)
  - `android_webview/browser/aw_browser_context_store.cc` (`kProfileNameKey = "name"`, `kProfilePathKey = "path"`, `entry->path = "Profile " + number`, implicit `"Default"` profile omitted from `profile.list`)
  - `android_webview/browser/aw_feature_list_creator.cc` (`GetPrefStorePath()` -> `<DIR_ANDROID_APP_DATA>/pref_store`, `kPersistentPrefsAllowlist`)
  - `android_webview/browser/aw_browser_context.cc` (`BuildStoragePath()` -> `<DIR_ANDROID_APP_DATA>/<relative_path>`)
- **Sanitization notes**: Device-specific client IDs, metrics logs, and timestamps have been replaced with deterministic placeholder values. Includes both Linkpoint `grid_*` profiles (`Profile 1`, `Profile 2`, `Profile 4`) and a non-Linkpoint profile (`third_party_sdk` -> `Profile 3`) to verify `GridWebViewStorageManager.parsePrefStoreProfilePaths()` attributes only Linkpoint grid profiles and leaves non-Linkpoint profiles in shared storage.
