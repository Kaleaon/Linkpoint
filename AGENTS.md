# Agent notes for `Linkpoint-Android`

Native Android port of Linkpoint (Kotlin, Compose, Filament).

Read `README.md` first: it lists what is implemented, what is
verified and by what, and what is not done (voice has not run live; the app
and its Filament view do run on physical devices — several testers run the
published APKs and report they work well).

## Run the tests, lint, and guardrails

Pull requests and GitHub Merge Queue runs are verified by `.github/workflows/ci.yml` (`pull_request`, `merge_group`, and `workflow_dispatch`, skipping unrelated downstream jobs at the job level via `preflight` outputs while reporting the aggregate outcome through `verify / Verify Gate`) and `.github/workflows/opensim-live.yml` (`OpenSim Live Gate`), and `.github/workflows/publish.yml` verifies and publishes releases from `main` on a 6-hour schedule (`0 */6 * * *`) whenever `main` has new non-docs changes since the latest release, or on manual `workflow_dispatch`. Required status checks for `main` are `verify / Verify Gate` and `OpenSim Live Gate` (see `docs/AUTO-PUBLISH.md` for the `refs/heads/main` ruleset command). Run the same verification suite locally before committing or opening a PR:

- Repository guardrails & local tooling scripts:
  - Unified repository guardrails (verifies existence, on-disk execute bits, and Git index mode `100755` for `gradlew`, `.githooks/pre-commit`, `.githooks/pre-push`, `tools/compile_materials.sh`, `tools/ci/setup_filament_matc.sh`, `tools/ci/check_pinned_actions.sh`, `tools/ci/check_repo_guardrails.sh`, `tools/ci/apply_main_ruleset.sh`, `tools/ci/audit_open_prs.py`, `tools/ci/check_source_scraping_tests.py`, `tools/ci/prune_merged_branches.py`, `tools/ci/prune_merged_branches.sh`, `tools/ci/summarize_verification_diff.py`, and `tools/opensim/install_libgdiplus.sh`, runs the action-pinning check, enforces the `.kt` source-scraping test ratchet allowlist in `tools/ci/source_scraping_test_allowlist.txt`, and validates `.github/dependabot.yml`, `.github/rulesets/main-protection.json`, and workflow/doc parity): `./tools/ci/check_repo_guardrails.sh`
  - CI & OpenSim helper unit tests (both run in `ci-helper-tests`; verifies `tools/ci/test_apply_main_ruleset.py`, `tools/ci/test_audit_open_prs.py`, `tools/ci/test_check_repo_guardrails.py`, `tools/ci/test_detect_ci_changes.py`, `tools/ci/test_pre_commit.py`, `tools/ci/test_pre_push_and_rulesets.py`, `tools/ci/test_prune_merged_branches.py`, `tools/ci/test_report_junit.py`, `tools/ci/test_summarize_verification_diff.py`, and OpenSim harness helpers): `python3 -m unittest discover -s tools/ci && python3 -m unittest discover -s tools/opensim`
  - GitHub Actions SHA-pinning check (verifies all external `uses:` references in `.github/workflows/*.yml` are pinned to 40-character commit SHAs): `./tools/ci/check_pinned_actions.sh`
  - Filament material compiler (compiles `materials/*.mat` into `app/src/main/assets/materials/*.filamat` using Filament `matc`): `MATC=/path/to/matc ./tools/compile_materials.sh` (or `./tools/compile_materials.sh` when `matc` is on `PATH`)
- Full CI check suite (Kotlin style + design token parity + native texcomp & J2K C++ tests + all modules + core benchmark/live & app instrumentation test compilation + AAR metadata + lint + release APK) with strict dependency verification:
  `./gradlew spotlessCheck :core:test :core:compileBenchmarkTestKotlin :core:compileLiveTestKotlin :mockgrid:test :app:verifyDesignTokensParity :app:testNativeTexcomp :app:testNativeJ2k :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:checkDebugAarMetadata :app:checkReleaseAarMetadata :app:lintDebug :app:lintRelease :app:assembleRelease --dependency-verification=strict --build-cache && ./gradlew :mockgrid:runOar --args=/tmp/linkpoint-test.oar -Plinkpoint.jvmOnly=true --dependency-verification=strict --build-cache && test -s /tmp/linkpoint-test.oar && rm -f /tmp/linkpoint-test.oar`
- Pure-JVM check suite (no Android SDK required; matches `core-and-mockgrid` in CI):
  `./gradlew :core:test :core:compileBenchmarkTestKotlin :core:compileLiveTestKotlin :mockgrid:test -Plinkpoint.jvmOnly=true --dependency-verification=strict --build-cache && ./gradlew :mockgrid:runOar --args=/tmp/linkpoint-test.oar -Plinkpoint.jvmOnly=true --dependency-verification=strict --build-cache && test -s /tmp/linkpoint-test.oar && rm -f /tmp/linkpoint-test.oar`
- Individual checks:
  - Kotlin style check on modified `.kt`/`.kts` files (Spotless + ktlint + `.editorconfig`, ratcheted from `origin/main` or `-PspotlessRatchetFrom=<ref>`, or full-repository unratcheted mode with `-PspotlessRatchetFrom=none` as used on scheduled and manual `workflow_dispatch` CI runs): `./gradlew spotlessCheck --dependency-verification=strict` (auto-format modified files with `./gradlew spotlessApply`, or check the full repository with `./gradlew spotlessCheck -PspotlessRatchetFrom=none -Plinkpoint.jvmOnly=true --dependency-verification=strict --no-configuration-cache --no-daemon`)
  - Core JVM protocol & decoder unit tests (includes a fake grid over real sockets): `./gradlew :core:test --dependency-verification=strict`
  - Core benchmark & live test compilation (also wired into `:core:check` and `:core:testClasses`; opt-in wall-clock benchmarks run via `./gradlew :core:benchmarkTest` and are excluded from `:core:test` and `:core:check`): `./gradlew :core:compileBenchmarkTestKotlin :core:compileLiveTestKotlin -Plinkpoint.jvmOnly=true --dependency-verification=strict`
  - App JVM unit tests: `./gradlew :app:testDebugUnitTest --dependency-verification=strict`
  - App instrumentation test compilation: `./gradlew :app:compileDebugAndroidTestKotlin --dependency-verification=strict`
  - Native texture compression C++17 tests (uses the host `CXX` or `c++` compiler; needs no Android NDK): `./gradlew :app:testNativeTexcomp --dependency-verification=strict`
  - Native JPEG 2000 OpenJPEG C++17 tests (uses the host `CC`/`cc` and `CXX`/`c++` compilers; needs no Android NDK): `./gradlew :app:testNativeJ2k --dependency-verification=strict`
  - Design token parity check: `./gradlew :app:verifyDesignTokensParity --dependency-verification=strict`
  - MockGrid unit tests and OAR archive generation: `./gradlew :mockgrid:test --dependency-verification=strict` and `./gradlew :mockgrid:runOar --args=/tmp/linkpoint-test.oar -Plinkpoint.jvmOnly=true --dependency-verification=strict`
  - Android Lint (strict: `abortOnError = true`, `warningsAsErrors = true`, `checkReleaseBuilds = true`, `error += "LintBaselineFixed"`, no baseline file): `./gradlew :app:lintDebug :app:lintRelease --dependency-verification=strict`
  - Kotlin compiler warnings: `allWarningsAsErrors = true` and `-Xreturn-value-checker=check` are enforced across `:core`, `:mockgrid`, and `:app` with no `DEPRECATION` downgrade. Do not add broad `@Suppress` annotations to hide real nullability, cast, unused-return-value, or unreachable-code warnings.
  - AAR metadata compatibility checks (`compileSdk = 37`, `targetSdk = 37`, Filament version pinned in `gradle/libs.versions.toml`): `./gradlew :app:checkDebugAarMetadata :app:checkReleaseAarMetadata --dependency-verification=strict`
  - Filament shader freshness (recompile `.filamat` bundles with the pinned `matc` and verify no drift): `./tools/compile_materials.sh && git diff --exit-code -- app/src/main/assets/materials`
  - Debug APK: `./gradlew :app:assembleDebug --dependency-verification=strict`
  - Release APK (unminified; `isMinifyEnabled = false`, `isShrinkResources = false`) & native debug symbols (when unstripped `.so` libraries are present): `./gradlew :app:assembleRelease :app:mergeReleaseNativeDebugMetadata --dependency-verification=strict --build-cache` (outputs in `app/build/outputs/apk/release/app-release.apk` and `app/build/outputs/native-debug-symbols/release/native-debug-symbols.zip`)
  - Android Managed Device instrumentation & JNI tests (Pixel 6 API 34 ATD emulator, matching `verify / Android App Instrumentation & JNI Tests` in CI): `./gradlew :app:pixel6Api34AtdDebugAndroidTest -Pandroid.testoptions.manageddevices.emulator.gpu=swiftshader_indirect --dependency-verification=strict --build-cache`
- Updating Gradle dependency verification metadata after upgrading plugins or dependencies in `gradle/libs.versions.toml`:
  - Automated refresh on open Dependabot Gradle PRs (`dependabot/gradle/*`): maintainers with `write`, `maintain`, or `admin` permission can trigger `.github/workflows/refresh-verification-metadata.yml` either by commenting `/refresh-verification` on the PR or by running `workflow_dispatch` with `pr_number` (from the Actions tab or `gh workflow run refresh-verification-metadata.yml -f pr_number=<PR>`).
  - Local refresh procedure:
    1. Temporarily enable keyservers (or remove `<key-servers enabled="false"/>`) in `gradle/verification-metadata.xml` if new PGP keys must be fetched, then run:
       `./gradlew :core:test :core:compileBenchmarkTestKotlin :core:compileLiveTestKotlin :mockgrid:test :app:verifyDesignTokensParity :app:testDebugUnitTest :app:checkDebugAarMetadata :app:checkReleaseAarMetadata :app:lintDebug :app:lintRelease :app:assembleDebug :app:assembleRelease :app:assembleDebugAndroidTest --write-verification-metadata pgp,sha256 --export-keys`
    2. Restore `<key-servers enabled="false"/>`, ensure every `<trusted-key>` in `gradle/verification-metadata.xml` is scoped to an explicit Maven `group` (never globally trusted), keep multi-OS `aapt2` SHA-256 entries (`linux`, `osx`, `windows`) updated, and commit `gradle/verification-metadata.xml` and `gradle/verification-keyring.keys` (do not commit the binary `gradle/verification-keyring.gpg` cache).
    3. Re-verify offline with `--dependency-verification=strict`.
- Against a REAL OpenSim, fully automated (downloads and configures OpenSim, creates an account, loads an OAR, runs the tests, stops it):
  `python3 tools/opensim/live.py` (add `--big` for a 770 MB real-world OAR, `--prefetch-big-oar` to download, verify SHA-256, and index that OAR into `~/.cache/linkpoint-opensim` without booting OpenSim, `--oar PATH` for your own, `--keep` to leave OpenSim up).
  Run `python3 -m unittest discover -s tools/opensim` to verify the helper script's SHA-256, OAR prefetch, JUnit wrapper, and safe ZIP extraction tests (also run in `ci-helper-tests` and `opensim-live` in CI).
  Needs `dotnet-sdk-8.0` and `libgdiplus`. Exit code is the result; `LIVE ...` lines in the Gradle output show what was measured.
- Live tests are in `core/src/liveTest/kotlin/app/linkpoint/core/` (run via `./gradlew :core:liveTest` or `python3 tools/opensim/live.py`, excluded from `:core:test` and `:core:check`) and skip themselves unless `OPENSIM_LOGIN_URL` (or `SL_USERNAME`/`SL_PASSWORD` for `SecondLifeLiveTest`) is set.

## Git hooks

The `:installGitHooks` task runs automatically on local Gradle builds (`:core:compileKotlin`, `:mockgrid:compileKotlin`, `:app:preBuild`) whenever `.git` is present and `CI` is unset. It configures `core.hooksPath = .githooks` and ensures `gradlew`, `.githooks/pre-commit`, and `.githooks/pre-push` (all `.githooks/*`) are executable. You can also run it manually:

```sh
./gradlew installGitHooks   # or: git config core.hooksPath .githooks
```

- `.githooks/pre-commit` runs `./tools/ci/check_repo_guardrails.sh`, checks staged J2K PNM fixture blobs for UTF-8 replacement corruption via `python3`, skips Python and Gradle checks on docs-only commits, runs `python3 -m unittest discover -s tools/ci` and `python3 -m unittest discover -s tools/opensim`, runs Filament `matc` shader freshness checks when shader sources (`materials/`), compiled `.filamat` bundles (`app/src/main/assets/materials/`), or the `filament` version entry in `gradle/libs.versions.toml` are staged, and runs `spotlessCheck` alongside `:core:compileBenchmarkTestKotlin`, `:core:compileLiveTestKotlin`, the design token parity, native texcomp (`:app:testNativeTexcomp`), native J2K (`:app:testNativeJ2k`), unit test, `:app:compileDebugAndroidTestKotlin`, AAR metadata, Android Lint, and MockGrid OAR guardrails. Run it directly at any time: `./.githooks/pre-commit`
- `.githooks/pre-push` blocks direct pushes targeting `refs/heads/main` so changes go through pull requests.

## Conventions

- Unknown values are shown as "—", never invented (repo FAKE_DATA_POLICY).
- Do not claim rendering works without running it: only compile-verification exists for `app/.../world/`.
- Do not suppress or baseline `RestrictedApi` or other `Error`/`Fatal` Android Lint checks; fix errors directly and keep `compileSdk = 37` and `targetSdk = 37` aligned with `app/build.gradle.kts`.
- Do not `pkill -f` a pattern that appears in your own command line (it kills your shell); use `pkill -x name` or PIDs.

## Testing policy (behavioral tests over source scraping)

- Do **not** write new unit tests under `app/src/test/kotlin/` that call `readText()` or `readLines()` on production `.kt` files or assert literal modifier/padding substrings. `./tools/ci/check_repo_guardrails.sh` runs `./tools/ci/check_source_scraping_tests.py` in the unconditional CI `preflight` job and rejects unlisted `.kt` source-scraping tests as well as increases above any legacy file's ceiling in `tools/ci/source_scraping_test_allowlist.txt`.
- Write behavioral tests instead:
  - Pure-Kotlin state/layout tests for coordinators, slot solvers, and reducers (for example `WorldHudCoordinatorTest.kt`).
  - Offline Robolectric Compose UI tests using `@RunWith(RobolectricTestRunner::class)`, `@Config(sdk = [35], application = TestLinkpointApp::class)`, and `createComposeRule()` to assert rendered `testTag`s, `>= 48.dp` touch targets, layout bounds, and interactive callbacks (see `app/src/test/kotlin/app/linkpoint/viewer/ui/CoreScreensComposeRobolectricTest.kt`, `PredictiveBackComposeRobolectricTest.kt`, and `WorldHudOverlaysComposeRobolectricTest.kt`).
- Tests that read non-Kotlin assets (XML string catalogs, `.mat` shaders, or `build.gradle.kts`) are automatically exempt.
- When migrating an allowlisted test away from `.kt` source scraping, remove its now-stale entry from `tools/ci/source_scraping_test_allowlist.txt` in the same pull request (stale entries fail `./tools/ci/check_repo_guardrails.sh` to lock in progress).

## Environment notes (learned the hard way)

- Maven Central answers HTTP 429 in bursts from some sandboxes; just retry the Gradle command after a minute (it resumes from what it downloaded).
- To compile and lint the app module (`compileSdk = 37`, `targetSdk = 37`, `minSdk = 26`) you need the Android SDK (platform 37.0, build-tools 37.0.0): install `cmdline-tools`, accept licenses (`yes | sdkmanager --licenses`), and run `sdkmanager "platforms;android-37.0" "build-tools;37.0.0"` (note the `.0` minor API suffix — there is no plain `android-37` package), then export `ANDROID_HOME=...` or put `sdk.dir=...` in `local.properties` (git-ignored). Toolchain: AGP 9.5.3 / Gradle 9.9.3 / Kotlin 2.5.0; AGP 9 has built-in Kotlin, so do NOT apply the `org.jetbrains.kotlin.android` plugin in `app/`. `./gradlew :app:assembleDebug`, `./gradlew :app:assembleRelease`, and `./gradlew :app:lintDebug` then work; nothing in `app/` renders on screen without a device or emulator.
- Live OpenSim tests: `python3 tools/opensim/live.py` (see the README). `--no-tests` leaves OpenSim running so you can probe it; a test written with `eventually { <boolean> }` returns at once on `false` because `false` is non-null — use `until { }` or `takeIf`.
- OpenSim's own source (github.com/opensim/opensim, raw files) is the quickest way to learn why it ignores something in an OAR.
