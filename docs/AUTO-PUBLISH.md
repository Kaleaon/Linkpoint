# Automatic publishing & CI

Linkpoint-Android verifies every pull request and publishes releases automatically from `main`. There is no manual release step.

## Continuous integration (`.github/workflows/ci.yml`)

Every `pull_request`, `merge_group` (GitHub Merge Queue), and manual `workflow_dispatch` delegates to `.github/workflows/reusable-verify.yml`, running three parallel isolated read-only jobs with per-PR concurrency cancellation. Each job first checks changed files against the PR base: if a pull request touches only `**.md` or `docs/**`, JDK, Android SDK, and Gradle steps are skipped so all required branch-protection checks still conclude with `success` immediately.

1. **Core & MockGrid JVM Tests** (`verify / Core & MockGrid JVM Tests`) — runs purely on JDK 21 without setting up the Android SDK by skipping `:app` in `settings.gradle.kts` (`-Plinkpoint.jvmOnly=true`), batching ratcheted `spotlessCheck`, `:core:test`, `:mockgrid:test`, and (when `verify_mockgrid_oar` is enabled) `:mockgrid:runOar` into a single `./gradlew --dependency-verification=strict --continue --build-cache --no-daemon` invocation
2. **Android App Unit Tests & Lint** (`verify / Android App Unit Tests & Lint`) — compiles and checks Filament `.filamat` freshness, then runs `./gradlew :app:verifyDesignTokensParity :app:testDebugUnitTest :app:checkDebugAarMetadata :app:lintDebug --dependency-verification=strict --continue --build-cache --no-daemon`
3. **Android App Debug & Release APKs** (`verify / Android App Debug & Release APKs`) — runs `./gradlew :app:checkReleaseAarMetadata :app:assembleDebug :app:assembleRelease --dependency-verification=strict --continue --build-cache --no-daemon` in parallel with tests and lint

Pull-request runs configure `gradle/actions/setup-gradle@v5` with `cache-read-only: true` so `.github/workflows/publish.yml` remains the sole `main` Gradle cache writer. Android jobs cache `platforms/android-37.0` + `build-tools/37.0.0` in a user-owned directory (`~/.cache/android-sdk-37`) via `actions/cache@v5` (key `android-sdk-linux-37.0-37.0.0-v2`) and symlink them into `$ANDROID_HOME`, avoiding root-owned path restore errors while re-accepting SDK licenses on every run and skipping `sdkmanager` package downloads on cache hits. On failure, JUnit XML and Android Lint reports are uploaded as workflow artifacts.

The `:installGitHooks` task runs automatically on the first local Gradle build (`:app:preBuild`, `:core:compileKotlin`, `:mockgrid:compileKotlin`) whenever `.git` is present and `CI` is unset, configuring `core.hooksPath = .githooks` and ensuring `gradlew` and `.githooks/*` (local pre-commit and pre-push guardrails) are executable. You can also run it manually:

```sh
./gradlew installGitHooks   # or: git config core.hooksPath .githooks
```

## Branch protection ruleset (`.github/rulesets/main-protection.json`) & Merge Queue

Server-side protection for `refs/heads/main` is defined declaratively in `.github/rulesets/main-protection.json` and complements the local `.githooks/pre-push` hook:

- **No direct pushes, force pushes, or deletion** on `refs/heads/main`, enforced for all contributors including repository administrators (`bypass_actors: []`).
- **Pull requests required** before merging to `main`.
- **Strict up-to-date branch checks** (`strict_required_status_checks_policy: true`) so PRs must include the latest `main` commit before merging.
- **Required status checks** (all from GitHub Actions, each triggered on both `pull_request` and `merge_group` so GitHub Merge Queue can also be enabled on `refs/heads/main`):
  - `verify / Core & MockGrid JVM Tests` (`.github/workflows/ci.yml` → `.github/workflows/reusable-verify.yml`)
  - `verify / Android App Unit Tests & Lint` (`.github/workflows/ci.yml` → `.github/workflows/reusable-verify.yml`)
  - `verify / Android App Debug & Release APKs` (`.github/workflows/ci.yml` → `.github/workflows/reusable-verify.yml`)
  - `OpenSim Live Gate` (`.github/workflows/opensim-live.yml` — always runs and passes when `opensim-live` skips UI-only or docs-only PRs)

Repository administrators can apply or verify the ruleset idempotently with GitHub CLI:

```sh
./tools/ci/apply_main_ruleset.sh --dry-run   # validate payload locally
./tools/ci/apply_main_ruleset.sh             # create or update ruleset on GitHub
./tools/ci/apply_main_ruleset.sh --verify    # confirm active server-side enforcement
```

To also enforce **GitHub Merge Queue** in the `refs/heads/main` ruleset (preventing concurrent PR merges from clobbering each other), add a `merge_queue` rule (`grouping_strategy: "ALLGREEN"`, `merge_method: "SQUASH"`, `check_response_timeout_minutes: 60`) to the ruleset and verify active rules with:

```sh
gh api repos/Kaleaon/Linkpoint-Android/rulesets --jq '.[] | {id, name, enforcement, rules: [.rules[].type]}'
```

## Risk-tiered Dependabot updates (`.github/dependabot.yml`)

Dependabot runs weekly without a wildcard Gradle catch-all group so breaking toolchain upgrades cannot bundle with routine library updates:

- **Dedicated lockstep groups (isolated from all other dependencies):**
  - `kotlin-plugins` (`org.jetbrains.kotlin.*`, `org.jetbrains.kotlin:*` — keeps Kotlin compiler and Gradle plugins aligned in one dedicated PR)
  - `filament-runtime` (`com.google.android.filament:*` — keeps Filament AAR artifacts aligned in one dedicated PR when unheld; currently held in `.github/dependabot.yml` and `gradle/libs.versions.toml` because upgrades require matching `matc` checksums and shader recompilation)
- **Routine library groups (`minor` and `patch` only):**
  - `androidx` (`androidx.*` — Compose, Activity, Lifecycle, Media3)
  - `kotlinx` (`org.jetbrains.kotlinx:*` — Coroutines, Serialization)
  - `app-libraries` (`io.coil-kt.coil3:*`, `io.getstream:*`, `junit:*`, `org.json:*`)
  - `github-actions` (`*`, limited to `minor` and `patch` so major action bumps get isolated review alongside `./tools/ci/check_pinned_actions.sh`)
- **Isolated standalone PRs:**
  - Any `major` version bump for routine libraries or GitHub Actions.
  - Standalone high-risk toolchain and networking dependencies: `com.android.*` (AGP), Gradle wrapper, `com.squareup.okhttp3:*`, `com.diffplug.spotless`, and KSP.
  - Note: `com.google.android.filament:*` updates are held in `.github/dependabot.yml` and `gradle/libs.versions.toml`; manual Filament upgrades must update `filament` (and its `# dependabot-hold:` / ignore version or lift the hold), add the matching Linux release archive digest in `tools/ci/filament_matc.sha256`, and recompile `app/src/main/assets/materials/*.filamat` with `./tools/compile_materials.sh`.

## OpenSim live protocol verification (`.github/workflows/opensim-live.yml`)

`.github/workflows/opensim-live.yml` runs with `permissions: contents: read` and per-PR concurrency cancellation to verify multi-region protocol behavior against a real two-region OpenSim `0.9.3.0` standalone grid (`Test Isle` and `Neighbour Isle`):

1. **Path-aware triggers without stalled checks** — runs on `pull_request`, `merge_group`, a nightly `schedule`, and manual `workflow_dispatch` (with a `big_oar` boolean input); redundant `push` to `main` triggers are omitted because `OpenSim Live Gate` is enforced on PRs and merge queue. Instead of top-level `paths` filters (which stall required branch checks when skipped), a `changes` job inspects changed files with `--no-renames` (diffing `HEAD^1 HEAD` on pull requests after verifying `HEAD^2` and defaulting to run if `HEAD^2` is missing or the diff is empty, or diffing `merge_group.base_sha..HEAD` on `merge_group` events) and enables simulator boot only when commits touch `core/`, `mockgrid/`, `tools/opensim/`, Gradle build configs, or `.github/workflows/opensim-live.yml`.
2. **Always-running gate job (`OpenSim Live Gate`)** — `opensim-live-gate` runs with `if: always()` and reports success when `opensim-live` passes or is intentionally skipped (for `app/`-only or `docs/`-only PRs), so branch protection and Merge Queue can safely require it.
3. **Simulator environment & caching** — installs JDK 21, `.NET 8`, and `libgdiplus`, configures `gradle/actions/setup-gradle@v5` with `cache-read-only: true` on pull requests (keeping Gradle cache writes limited to non-PR runs), caches `~/.cache/linkpoint-opensim/opensim-0.9.3.0.zip` and (on `--big` runs) `~/.cache/linkpoint-opensim/OAR-Furniture_Vault(1X1).tgz` under separate `actions/cache@v5` keys, and executes `python3 tools/opensim/live.py` (which passes `-Plinkpoint.jvmOnly=true` so Gradle skips `:app`, plus `--big` on nightly schedules and `big_oar: true` dispatches). On failure, `/tmp/linkpoint-opensim/opensim.log` and JUnit XML/HTML reports are uploaded under a unique artifact name.
4. **Local parity** — run `python3 tools/opensim/live.py` locally (with `--big`, `--oar PATH`, `--keep`, `--no-tests`, or `--tests PATTERN`). The runner builds the test OAR via `:mockgrid:runOar` and exports `OPENSIM_LOGIN_URL`, `OPENSIM_REGION="Test Isle"`, and two test accounts so all four `*OpenSimLive*` suites execute. `SecondLifeLiveTest` is intentionally excluded from pull request workflows so untrusted forks never access Second Life credentials.

## Automatic release publishing (`.github/workflows/publish.yml`)

`.github/workflows/publish.yml` is the unified `main` verification and release pipeline. It defaults to `permissions: contents: read` and splits building from publishing across isolated jobs:

1. **Trigger** — every push to `main` that changes code or build files.
   Pushes that only touch Markdown (`**.md`) or `docs/**` do not trigger either workflow.
   The workflow can also be run by hand from the Actions tab
   ("Publish Android release" → "Run workflow").
2. **`verify` job (`contents: read`)** — calls `./.github/workflows/reusable-verify.yml` (`assemble_apks: false`, `verify_mockgrid_oar: true`) before `build`, running repository guardrails, Filament `.filamat` freshness, ratcheted `spotlessCheck`, `:core:test`, `:mockgrid:test`, `:mockgrid:runOar`, `:app:verifyDesignTokensParity`, `:app:testDebugUnitTest`, `:app:checkDebugAarMetadata`, and `:app:lintDebug`.
3. **`build` job (`needs: [verify]`, `if: github.ref == 'refs/heads/main'`, `environment: production-release`, `contents: read`)** —
   - Runs only after `verify` succeeds on `refs/heads/main`, inside the `production-release` GitHub Environment (whose deployment branch policy allows only `main`) so unreviewed branches cannot access production signing secrets.
   - Verifies repository guardrails (`tools/ci/check_repo_guardrails.sh`).
   - Stamps the release APK manifest with `versionName = 2.0.<run-102>` (tag `v2.0.0.<run number>`) and
     `versionCode = 1000 + <run number>` (passed to Gradle via `env:` as
     `LINKPOINT_VERSION_CODE` / `LINKPOINT_VERSION_NAME` — with optional
     `-PlinkpointVersionCode` / `-PlinkpointVersionName` CLI fallback — and
     injected lazily into `SingleArtifact.MERGED_MANIFEST` via
     `androidComponents` in `app/build.gradle.kts` so `BuildConfig` stays static
     and Gradle configuration/compilation caches stay warm across runs; runtime
     code reads the installed version from Android `PackageInfo` with `BuildConfig`
     fallback for JVM tests). The code strictly increases, so each APK
     installs as an update over the previous one.
   - Runs `:app:checkReleaseAarMetadata`, `:app:assembleRelease`, and
     `:app:mergeReleaseNativeDebugMetadata` with `-PrequireReleaseSigning=true`
     using an ephemeral keystore decoded from GitHub Actions secrets into
     `$RUNNER_TEMP` (shredded immediately after the build).
   - Verifies the release APK signature with
     `apksigner verify --min-sdk-version 26 --print-certs` (rejecting
     `CN=Android Debug` and the retired `debug.keystore` certificate), then
     packages and verifies `sha256sum -c` for:
     - `Linkpoint-<versionName>.apk` + `.sha256`
     - `Linkpoint-<versionName>-mapping.zip` + `.sha256` (the R8 `mapping.txt`
       compressed with `zip -9 -j`, with `SourceFile` and `LineNumberTable`
       retained for `retrace`)
     - `Linkpoint-<versionName>-native-symbols.zip` + `.sha256` (extracted via
       `ndk.debugSymbolLevel = "FULL"` whenever unstripped native `.so`
       libraries are present; skipped cleanly when all bundled `.so` libraries
       are pre-stripped)
     and uploads them as a versioned workflow artifact
     (`linkpoint-release-apk-<run number>`).
4. **`release` job (`needs: [verify, build]`; scoped to `contents: write`, `attestations: write`, `id-token: write`)** —
   - Runs in an isolated workspace **without** checking out repository code
     or build scripts.
   - Downloads the build artifact and re-verifies `sha256sum -c` for the APK
     and every symbol archive.
   - Generates SLSA build provenance attestations for the APK and symbol
     archives with `actions/attest-build-provenance@v4`.
   - Creates a GitHub Release tagged `v2.0.0.<run number>` (marked *latest*)
     via `gh release create` with the APK, symbol archives, and
     their `.sha256` files attached and their SHA-256 digests in the release
     notes. Auto-generated notes list the commits and PRs in the release.

The newest build is always at:
<https://github.com/Kaleaon/Linkpoint-Android/releases/latest>

Every build ever published is at:
<https://github.com/Kaleaon/Linkpoint-Android/releases>

## Verifying a downloaded APK and symbol archives

Download the release files and their matching `.sha256` checksum files from the
release page, then verify the SHA-256 checksums and GitHub Actions SLSA build
provenance attestations:

```sh
sha256sum -c Linkpoint-<versionName>.apk.sha256
sha256sum -c Linkpoint-<versionName>-mapping.zip.sha256
gh attestation verify Linkpoint-<versionName>.apk --repo Kaleaon/Linkpoint-Android
gh attestation verify Linkpoint-<versionName>-mapping.zip --repo Kaleaon/Linkpoint-Android
```

If `Linkpoint-<versionName>-native-symbols.zip` is attached to the release,
verify it the same way:

```sh
sha256sum -c Linkpoint-<versionName>-native-symbols.zip.sha256
gh attestation verify Linkpoint-<versionName>-native-symbols.zip --repo Kaleaon/Linkpoint-Android
```

## Decoding crash stack traces with release symbols

Crash reports captured by `AutoBugReporter` (serialized via `BugReport` in
`core/src/main/kotlin/app/linkpoint/core/diagnostics/BugReportModels.kt`)
include `appVersion`, `abi`, `exceptionClass`, and `stackTrace`. Because release
APKs are minified by R8, decode managed Kotlin/Java stack traces with the
matching release's mapping archive:

1. Match `BugReport.appVersion` (for example `2.0.1`) to the corresponding
   GitHub Release and download `Linkpoint-<versionName>-mapping.zip` and
   `Linkpoint-<versionName>-mapping.zip.sha256`.
2. Verify the archive digest and unpack `mapping.txt`:
   ```sh
   sha256sum -c Linkpoint-<versionName>-mapping.zip.sha256
   unzip Linkpoint-<versionName>-mapping.zip -d symbols/
   ```
3. Save `BugReport.exceptionClass` and `BugReport.stackTrace` to a text file
   (e.g. `stacktrace.txt`) and run Android SDK `retrace`:
   ```sh
   "$ANDROID_HOME/cmdline-tools/latest/bin/retrace" symbols/mapping.txt stacktrace.txt
   ```
4. For Android 11+ native exits (`BugReportSeverity.NATIVE_OR_ANR`), if the
   release includes `Linkpoint-<versionName>-native-symbols.zip`, verify its
   checksum, unpack it, and symbolize native frames for the report's
   `BugReport.abi` (for example `arm64-v8a`) with `ndk-stack` or
   `llvm-symbolizer`:
   ```sh
   sha256sum -c Linkpoint-<versionName>-native-symbols.zip.sha256
   unzip Linkpoint-<versionName>-native-symbols.zip -d native-symbols/
   ndk-stack -sym "native-symbols/<abi>" -dump native-crash.txt
   ```
   *(Note: third-party `.so` libraries shipped pre-stripped by upstream AARs do
   not contain DWARF debug info, so `Linkpoint-<versionName>-native-symbols.zip`
   is only emitted when unstripped native libraries are part of the build.)*

## Installing and updating on Android

1. Download `Linkpoint-<versionName>.apk` from the *latest* release on
   your phone or Quest.
2. Open it and tap **Install** (or **Update** if Linkpoint is already
   installed — Android preserves your saved login, settings, and cache
   because the signing key matches and `versionCode` is higher). If you are
   upgrading from an older build signed with the retired `debug.keystore`,
   uninstall the old app once before installing the new release APK; the
   in-app updater (`UpdateSigner`) will also reject the mismatched key until
   that one-time reinstall is completed.
3. On Quest (Horizon OS), sideload with `adb install -r Linkpoint-*.apk`
   or SideQuest.

## Signing key

Published releases are signed exclusively with a private release keystore held
in the `production-release` GitHub Environment secrets — no `.keystore` or
`.jks` file is committed to the repository. Configure the `production-release`
GitHub Environment with a deployment branch policy allowing only `main`, and
store the following environment secrets for `.github/workflows/publish.yml`:

- `RELEASE_KEYSTORE_BASE64`: Base64-encoded release keystore file (decoded into
  `$RUNNER_TEMP` with mode `600` before `:app:assembleRelease` and shredded in
  an `if: always()` cleanup step).
- `RELEASE_STORE_PASSWORD`: Keystore password.
- `RELEASE_KEY_ALIAS`: Signing key alias.
- `RELEASE_KEY_PASSWORD`: Signing key password.

In `app/build.gradle.kts`, `signingConfigs.release` is created only when
`RELEASE_KEYSTORE_PATH`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, and
`RELEASE_KEY_PASSWORD` are all non-blank. Local `:app:assembleRelease` builds
without those variables remain unsigned (`app-release-unsigned.apk`), while
passing `-PrequireReleaseSigning=true` (as `publish.yml` does) fails the build
closed if any signing variable or the keystore file is missing. Debug builds
(`:app:assembleDebug`, `:app:testDebugUnitTest`) continue to use Android's
standard local debug keystore without requiring any secrets.

**Migrating from `debug.keystore` builds:** Users who previously installed an
APK signed with the retired `debug.keystore` certificate must perform a
one-time uninstall before installing a release signed with the private release
key. Every subsequent release signed with the private release key updates in
place.

## If a publish fails

Open the failed run in the Actions tab — the step that failed is the
diagnosis, and any failing JUnit XML or Android Lint reports are attached
as the `publish-failure-reports-<run number>` workflow artifact. Common causes: a
failing `:core` or `:app` unit test or new Android Lint error (fix the
issue locally with `./gradlew :core:test :app:testDebugUnitTest :app:lintDebug --dependency-verification=strict`),
a missing `gradlew` execute bit (guarded by `.githooks/pre-commit` and
`chmod +x` in CI), a dependency verification failure after upgrading a
library or plugin in `gradle/libs.versions.toml` (for open Dependabot Gradle
PRs on `dependabot/gradle/*`, maintainers can run
`.github/workflows/refresh-verification-metadata.yml` by commenting
`/refresh-verification` on the PR or triggering `workflow_dispatch` with
`pr_number` from the Actions tab or `gh workflow run refresh-verification-metadata.yml -f pr_number=<PR>`;
otherwise refresh `gradle/verification-metadata.xml` and
`gradle/verification-keyring.keys` locally with
`./gradlew :core:test :mockgrid:test :app:testDebugUnitTest :app:checkDebugAarMetadata :app:checkReleaseAarMetadata :app:lintDebug :app:assembleDebug :app:assembleRelease --write-verification-metadata pgp,sha256 --export-keys`,
restore `<key-servers enabled="false"/>` with group-scoped `<trusted-keys>` and
multi-OS `aapt2` SHA-256 digests, and re-verify with
`--dependency-verification=strict`), or Maven Central rate-limiting on a cold
cache (`gradle/actions/setup-gradle@v5` persists the Gradle wrapper
distribution, Maven artifacts, and `--build-cache` task outputs across runs
alongside `actions/cache@v5` for Android SDK `platforms;android-37.0` and
`build-tools;37.0.0`, while SDK licenses are re-accepted on every run;
re-run the workflow if an initial cold populate hits HTTP 429).
