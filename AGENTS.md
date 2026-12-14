# Agent notes for `Linkpoint-Android`

Native Android port of Linkpoint (Kotlin, Compose, Filament).

Read `README.md` first: it lists what is implemented, what is
verified and by what, and what is not done (voice has not run live; the app
and its Filament view do run on physical devices — several testers run the
published APKs and report they work well).

## Run the tests, lint, and guardrails

Pull requests and GitHub Merge Queue runs are verified by `.github/workflows/ci.yml` (`pull_request`, `merge_group`, and `workflow_dispatch`, skipping SDK and Gradle steps on docs-only PRs while still reporting passing checks) and `.github/workflows/opensim-live.yml` (`OpenSim Live Gate`), and code pushes to `main` are verified and published once by `.github/workflows/publish.yml` (skipping Markdown and `docs/` pushes). Required status checks for `main` are `verify / Core & MockGrid JVM Tests`, `verify / Android App Unit Tests & Lint`, `verify / Android App Debug & Release APKs`, `verify / Android App Instrumentation & JNI Tests`, and `OpenSim Live Gate` (see `docs/AUTO-PUBLISH.md` for the `refs/heads/main` ruleset command). Run the same verification suite locally before committing or opening a PR:

- Repository guardrails & local tooling scripts:
  - Unified repository guardrails (verifies existence, on-disk execute bits, and Git index mode `100755` for `gradlew`, `.githooks/pre-commit`, `.githooks/pre-push`, `tools/compile_materials.sh`, `tools/ci/setup_filament_matc.sh`, `tools/ci/check_pinned_actions.sh`, `tools/ci/check_repo_guardrails.sh`, and `tools/ci/apply_main_ruleset.sh`, runs the action-pinning check, and validates `.github/dependabot.yml` and `.github/rulesets/main-protection.json`): `./tools/ci/check_repo_guardrails.sh`
  - CI helper unit tests (verifies the shared read-only JUnit reporter in `tools/ci/report_junit.py`): `python3 -m unittest discover -s tools/ci`
  - GitHub Actions SHA-pinning check (verifies all external `uses:` references in `.github/workflows/*.yml` are pinned to 40-character commit SHAs): `./tools/ci/check_pinned_actions.sh`
  - Filament material compiler (compiles `materials/*.mat` into `app/src/main/assets/materials/*.filamat` using Filament `matc`): `MATC=/path/to/matc ./tools/compile_materials.sh` (or `./tools/compile_materials.sh` when `matc` is on `PATH`)
- Full CI check suite (Kotlin style + design token parity + all modules + AAR metadata + lint + debug & release APKs) with strict dependency verification:
  `./gradlew spotlessCheck :core:test :mockgrid:test :app:verifyDesignTokensParity :app:testDebugUnitTest :app:checkDebugAarMetadata :app:checkReleaseAarMetadata :app:lintDebug :app:assembleDebug :app:assembleRelease --dependency-verification=strict --build-cache && ./gradlew :mockgrid:runOar --args=/tmp/linkpoint-test.oar -Plinkpoint.jvmOnly=true --dependency-verification=strict --build-cache && test -s /tmp/linkpoint-test.oar && rm -f /tmp/linkpoint-test.oar`
- Pure-JVM check suite (no Android SDK required; matches `core-and-mockgrid` in CI):
  `./gradlew :core:test :mockgrid:test -Plinkpoint.jvmOnly=true --dependency-verification=strict --build-cache && ./gradlew :mockgrid:runOar --args=/tmp/linkpoint-test.oar -Plinkpoint.jvmOnly=true --dependency-verification=strict --build-cache && test -s /tmp/linkpoint-test.oar && rm -f /tmp/linkpoint-test.oar`
- Individual checks:
  - Kotlin style check on modified `.kt`/`.kts` files (Spotless + ktlint + `.editorconfig`, ratcheted from `origin/main` or `-PspotlessRatchetFrom=<ref>`): `./gradlew spotlessCheck --dependency-verification=strict` (auto-format modified files with `./gradlew spotlessApply`)
  - Core JVM protocol & decoder unit tests (includes a fake grid over real sockets): `./gradlew :core:test --dependency-verification=strict`
  - App JVM unit tests: `./gradlew :app:testDebugUnitTest --dependency-verification=strict`
  - Design token parity check: `./gradlew :app:verifyDesignTokensParity --dependency-verification=strict`
  - MockGrid unit tests and OAR archive generation: `./gradlew :mockgrid:test --dependency-verification=strict` and `./gradlew :mockgrid:runOar --args=/tmp/linkpoint-test.oar -Plinkpoint.jvmOnly=true --dependency-verification=strict`
  - Android Lint (strict: `abortOnError = true`, `warningsAsErrors = true`, `checkReleaseBuilds = true`, `error += "LintBaselineFixed"`, no baseline file): `./gradlew :app:lintDebug --dependency-verification=strict`
  - Kotlin compiler warnings: `allWarningsAsErrors = true` and `-Xreturn-value-checker=check` are enforced across `:core`, `:mockgrid`, and `:app` with no `DEPRECATION` downgrade. Do not add broad `@Suppress` annotations to hide real nullability, cast, unused-return-value, or unreachable-code warnings.
  - AAR metadata compatibility checks (`compileSdk = 37`, `targetSdk = 37`, Filament version pinned in `gradle/libs.versions.toml`): `./gradlew :app:checkDebugAarMetadata :app:checkReleaseAarMetadata --dependency-verification=strict`
  - Filament shader freshness (recompile `.filamat` bundles with the pinned `matc` and verify no drift): `./tools/compile_materials.sh && git diff --exit-code -- app/src/main/assets/materials`
  - Debug APK: `./gradlew :app:assembleDebug --dependency-verification=strict`
  - Release APK (R8 minification, resource shrinking, and vital lint) & symbols (R8 `mapping.txt` + native debug symbols when unstripped `.so` libraries are present): `./gradlew :app:assembleRelease :app:mergeReleaseNativeDebugMetadata --dependency-verification=strict --build-cache` (outputs in `app/build/outputs/apk/release/app-release.apk`, `app/build/outputs/mapping/release/mapping.txt`, and `app/build/outputs/native-debug-symbols/release/native-debug-symbols.zip`)
- Updating Gradle dependency verification metadata after upgrading plugins or dependencies in `gradle/libs.versions.toml`:
  - Automated refresh on open Dependabot Gradle PRs (`dependabot/gradle/*`): maintainers with `write`, `maintain`, or `admin` permission can trigger `.github/workflows/refresh-verification-metadata.yml` either by commenting `/refresh-verification` on the PR or by running `workflow_dispatch` with `pr_number` (from the Actions tab or `gh workflow run refresh-verification-metadata.yml -f pr_number=<PR>`).
  - Local refresh procedure:
    1. Temporarily enable keyservers (or remove `<key-servers enabled="false"/>`) in `gradle/verification-metadata.xml` if new PGP keys must be fetched, then run:
       `./gradlew :core:test :mockgrid:test :app:verifyDesignTokensParity :app:testDebugUnitTest :app:checkDebugAarMetadata :app:checkReleaseAarMetadata :app:lintDebug :app:assembleDebug :app:assembleRelease --write-verification-metadata pgp,sha256 --export-keys`
    2. Restore `<key-servers enabled="false"/>`, ensure every `<trusted-key>` in `gradle/verification-metadata.xml` is scoped to an explicit Maven `group` (never globally trusted), keep multi-OS `aapt2` SHA-256 entries (`linux`, `osx`, `windows`) updated, and commit `gradle/verification-metadata.xml` and `gradle/verification-keyring.keys` (do not commit the binary `gradle/verification-keyring.gpg` cache).
    3. Re-verify offline with `--dependency-verification=strict`.
- Against a REAL OpenSim, fully automated (downloads and configures OpenSim, creates an account, loads an OAR, runs the tests, stops it):
  `python3 tools/opensim/live.py` (add `--big` for a 770 MB real-world OAR, `--prefetch-big-oar` to download, verify SHA-256, and index that OAR into `~/.cache/linkpoint-opensim` without booting OpenSim, `--oar PATH` for your own, `--keep` to leave OpenSim up).
  Run `python3 -m unittest discover -s tools/opensim` to verify the helper script's SHA-256, OAR prefetch, and safe ZIP extraction tests.
  Needs `dotnet-sdk-8.0` and `libgdiplus`. Exit code is the result; `LIVE ...` lines in the Gradle output show what was measured.
- Live tests are in `core/src/liveTest/kotlin/app/linkpoint/core/` (run via `./gradlew :core:liveTest` or `python3 tools/opensim/live.py`, excluded from `:core:test` and `:core:check`) and skip themselves unless `OPENSIM_LOGIN_URL` (or `SL_USERNAME`/`SL_PASSWORD` for `SecondLifeLiveTest`) is set.

## Git hooks

The `:installGitHooks` task runs automatically on local Gradle builds (`:core:compileKotlin`, `:mockgrid:compileKotlin`, `:app:preBuild`) whenever `.git` is present and `CI` is unset. It configures `core.hooksPath = .githooks` and ensures `gradlew`, `.githooks/pre-commit`, and `.githooks/pre-push` (all `.githooks/*`) are executable. You can also run it manually:

```sh
./gradlew installGitHooks   # or: git config core.hooksPath .githooks
```

- `.githooks/pre-commit` runs `./tools/ci/check_repo_guardrails.sh`, checks staged J2K PNM fixtures for UTF-8 replacement corruption, runs Filament `matc` shader freshness checks when shader sources (`materials/`), compiled `.filamat` bundles (`app/src/main/assets/materials/`), or the `filament` version entry in `gradle/libs.versions.toml` are staged, and runs `spotlessCheck` alongside the design token parity, unit test, AAR metadata, Android Lint, and MockGrid OAR guardrails. Run it directly at any time: `./.githooks/pre-commit`
- `.githooks/pre-push` blocks direct pushes targeting `refs/heads/main` so changes go through pull requests.

## Conventions

- Unknown values are shown as "—", never invented (repo FAKE_DATA_POLICY).
- Do not claim rendering works without running it: only compile-verification exists for `app/.../world/`.
- Do not suppress or baseline `RestrictedApi` or other `Error`/`Fatal` Android Lint checks; fix errors directly and keep `compileSdk = 37` and `targetSdk = 37` aligned with `app/build.gradle.kts`.
- Do not `pkill -f` a pattern that appears in your own command line (it kills your shell); use `pkill -x name` or PIDs.

## Environment notes (learned the hard way)

- Maven Central answers HTTP 429 in bursts from some sandboxes; just retry the Gradle command after a minute (it resumes from what it downloaded).
- To compile and lint the app module (`compileSdk = 37`, `targetSdk = 37`, `minSdk = 26`) you need the Android SDK (platform 37.0, build-tools 37.0.0): install `cmdline-tools`, accept licenses (`yes | sdkmanager --licenses`), and run `sdkmanager "platforms;android-37.0" "build-tools;37.0.0"` (note the `.0` minor API suffix — there is no plain `android-37` package), then export `ANDROID_HOME=...` or put `sdk.dir=...` in `local.properties` (git-ignored). Toolchain: AGP 9.5.3 / Gradle 9.9.3 / Kotlin 2.5.0; AGP 9 has built-in Kotlin, so do NOT apply the `org.jetbrains.kotlin.android` plugin in `app/`. `./gradlew :app:assembleDebug`, `./gradlew :app:assembleRelease`, and `./gradlew :app:lintDebug` then work; nothing in `app/` renders on screen without a device or emulator.
- Live OpenSim tests: `python3 tools/opensim/live.py` (see the README). `--no-tests` leaves OpenSim running so you can probe it; a test written with `eventually { <boolean> }` returns at once on `false` because `false` is non-null — use `until { }` or `takeIf`.
- OpenSim's own source (github.com/opensim/opensim, raw files) is the quickest way to learn why it ignores something in an OAR.
