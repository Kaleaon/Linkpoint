# Automatic publishing & CI

Linkpoint-Android verifies every pull request and publishes releases automatically from `main`. There is no manual release step.

## Continuous integration (`.github/workflows/ci.yml`)

Every `pull_request`, `merge_group` (GitHub Merge Queue), and manual `workflow_dispatch` delegates to `.github/workflows/reusable-verify.yml`, running four parallel isolated read-only jobs (gated by a `preflight` guardrail and change-detection job) with per-PR concurrency cancellation. Each job checks changed files against the PR base: if a pull request touches only `**.md` or `docs/**`, JDK, Android SDK, and Gradle steps are skipped so all required branch-protection checks still conclude with `success` immediately.

1. **Core & MockGrid JVM Tests** (`verify / Core & MockGrid JVM Tests`) — runs purely on JDK 21 without setting up the Android SDK by skipping `:app` in `settings.gradle.kts` (`-Plinkpoint.jvmOnly=true`), running `spotlessCheck` (ratcheted against the PR/merge-queue/push base on `pull_request`, `merge_group`, and `push` events, or in unratcheted full-repository mode via `-PspotlessRatchetFrom=none` on `schedule` and manual `workflow_dispatch` runs), `:core:test`, `:core:compileBenchmarkTestKotlin`, `:core:compileLiveTestKotlin` (opt-in `:core:benchmarkTest` and `:core:liveTest` execution stays excluded from PR JVM runs), `:mockgrid:test`, and (when `verify_mockgrid_oar` is enabled) `:mockgrid:runOar` with `--dependency-verification=strict --build-cache --no-daemon`
2. **Android App Unit Tests & Lint** (`verify / Android App Unit Tests & Lint`) — compiles and checks Filament `.filamat` freshness, then runs `./gradlew :app:verifyDesignTokensParity :app:testNativeTexcomp :app:testNativeJ2k :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:checkDebugAarMetadata :app:lintDebug --dependency-verification=strict --continue --build-cache --no-daemon --stacktrace` followed sequentially by `./gradlew :app:lintRelease --dependency-verification=strict --continue --build-cache --no-daemon --stacktrace`
3. **Android App Debug & Release APKs** (`verify / Android App Debug & Release APKs`) — runs `./gradlew :app:checkReleaseAarMetadata :app:assembleRelease --dependency-verification=strict --continue --build-cache --no-daemon` in parallel with tests and lint, then verifies the unminified universal ARM (`arm64-v8a`, `armeabi-v7a`) release APK against native ABI parity, 16 KB alignment, and the 175 MiB (`183,500,800` bytes) size ceiling via `tools/ci/verify_apk_native_alignment.py`
4. **Android App Instrumentation & JNI Tests** (`verify / Android App Instrumentation & JNI Tests`) — provisions the Android API 34 ATD system image and runs `./gradlew :app:pixel6Api34AtdDebugAndroidTest -Pandroid.testoptions.manageddevices.emulator.gpu=swiftshader_indirect --dependency-verification=strict --build-cache --no-daemon --stacktrace`

Pull-request runs configure `gradle/actions/setup-gradle@v5` with `cache-read-only: true` so `.github/workflows/publish.yml` remains the sole `main` Gradle cache writer. Android jobs cache `platforms/android-37.0` + `build-tools/37.0.0` + `ndk/28.2.13676358` in a user-owned directory (`~/.cache/android-sdk-37`) via `actions/cache@v6` (key `android-sdk-linux-37.0-37.0.0-ndk-28.2.13676358-v1`) and symlink them into `$ANDROID_HOME`, avoiding root-owned path restore errors while re-accepting SDK licenses on every run and skipping `sdkmanager` package downloads on cache hits. On failure, JUnit XML and Android Lint reports are uploaded as workflow artifacts.

The `:installGitHooks` task runs automatically on the first local Gradle build (`:app:preBuild`, `:core:compileKotlin`, `:mockgrid:compileKotlin`) whenever `.git` is present and `CI` is unset, configuring `core.hooksPath = .githooks` and ensuring `gradlew` and `.githooks/*` (local pre-commit and pre-push guardrails) are executable. You can also run it manually:

```sh
./gradlew installGitHooks   # or: git config core.hooksPath .githooks
```

## Branch protection ruleset (`.github/rulesets/main-protection.json`) & Merge Queue

Server-side protection for `refs/heads/main` is defined declaratively in `.github/rulesets/main-protection.json` and complements the local `.githooks/pre-push` hook:

- **No direct pushes, force pushes, or deletion** on `refs/heads/main`, enforced for all contributors including repository administrators (`bypass_actors: []`).
- **Pull requests required** before merging to `main`.
- **GitHub Merge Queue (`merge_queue` rule)** enabled declaratively with `grouping_strategy: "ALLGREEN"`, `merge_method: "MERGE"`, `check_response_timeout_minutes: 60`, `max_entries_to_build: 5`, `max_entries_to_merge: 5`, `min_entries_to_merge: 1`, and `min_entries_to_merge_wait_minutes: 2` so ready pull requests merge cleanly without manual back-merge commits.
- **Strict up-to-date branch checks** (`strict_required_status_checks_policy: true`) paired with path-aware `merge_group` change detection in `.github/workflows/reusable-verify.yml` and `.github/workflows/opensim-live.yml`.
- **Required status checks** (all from GitHub Actions, each triggered on both `pull_request` and `merge_group`):
  - `verify / Verify Gate` (`.github/workflows/ci.yml` → `.github/workflows/reusable-verify.yml` — runs unless cancelled and passes when `preflight` succeeds and every enabled downstream job succeeds while every disabled downstream job is `skipped`)
  - `verify / Sensitive Path Gate` (`.github/workflows/ci.yml` → `.github/workflows/reusable-verify.yml` — passes immediately for non-sensitive PRs and on `merge_group`, and requires an authorized `.github/CODEOWNERS` approval on the current head SHA when `.github/sensitive-paths.json` classifies a pull request as sensitive)
  - `OpenSim Live Gate` (`.github/workflows/opensim-live.yml` — always runs and passes when `opensim-live` skips UI-only or docs-only PRs)
- **Automatic head-branch deletion** (`delete_branch_on_merge: true`) configured on the repository by `tools/ci/apply_main_ruleset.sh` so GitHub deletes merged pull request branches automatically without extra workflow tokens.

Repository administrators can apply or verify both rulesets (`.github/rulesets/main-protection.json` and `.github/rulesets/shared-branches-protection.json`, including `merge_queue`) and `delete_branch_on_merge: true` idempotently with GitHub CLI, or via the administrator-gated manual sync workflow (`.github/workflows/ruleset-sync.yml`):

```sh
./tools/ci/apply_main_ruleset.sh --dry-run          # validate payload locally (offline)
./tools/ci/apply_main_ruleset.sh                    # create or update rulesets and enable delete_branch_on_merge (admin)
./tools/ci/apply_main_ruleset.sh --verify           # confirm active rulesets, empty bypass_actors, merge_queue, and delete_branch_on_merge (admin)
./tools/ci/apply_main_ruleset.sh --verify-effective # verify effective rules on main (read-only GITHUB_TOKEN)
```

### Automated live ruleset drift check (`.github/workflows/ruleset-drift-check.yml`)

`.github/workflows/ruleset-drift-check.yml` is the single consolidated ruleset drift workflow and runs on a 6-hour `schedule` (`0 */6 * * *`), on `push` to `main` touching `.github/rulesets/**`, `tools/ci/apply_main_ruleset.sh`, or `.github/workflows/ruleset-drift-check.yml`, and on manual `workflow_dispatch` with `permissions: contents: read`. It validates declarative rulesets once via `./tools/ci/apply_main_ruleset.sh --dry-run` and runs `./tools/ci/apply_main_ruleset.sh --verify-effective` with `GITHUB_TOKEN` to query `GET /repos/Kaleaon/Linkpoint-Android/rules/branches/main`, emitting a workflow error annotation and step-summary remediation instructions if `refs/heads/main` has zero active rulesets or if `deletion`, `non_fast_forward`, `pull_request` (`required_approving_review_count`, `dismiss_stale_reviews_on_push`, `require_code_owner_review`, `require_last_push_approval`, and `required_review_thread_resolution`), `required_status_checks` (`strict_required_status_checks_policy: true` and all required GitHub Actions checks with `integration_id: 15368`), or `merge_queue` (all seven merge-queue parameters) diverge from `.github/rulesets/main-protection.json`.

- **`--verify-effective` (read-only, always run in CI):** Queries `/repos/<owner>/<repo>/rules/branches/main` with `contents: read` (`GITHUB_TOKEN`). It validates `deletion`, `non_fast_forward`, all five `pull_request` review parameters, `required_status_checks`, and all seven `merge_queue` parameters automatically, but `/rules/branches/main` does not expose `bypass_actors`, shared branch rulesets, or `delete_branch_on_merge`.
- **`--verify` via `RULESET_AUDIT_TOKEN` (full admin audit in CI or manual):** Provision a fine-grained personal access token scoped solely to `Kaleaon/Linkpoint-Android` with Repository permission **Administration: Read-only** and store it as the `RULESET_AUDIT_TOKEN` repository secret. When `secrets.RULESET_AUDIT_TOKEN` is configured, `.github/workflows/ruleset-drift-check.yml` runs `./tools/ci/apply_main_ruleset.sh --repo "${GITHUB_REPOSITORY}" --verify` using that token (never falling back to `github.token`) on every scheduled, push-to-`main`, and manual run to additionally verify non-zero active branch rulesets, `enforcement: "active"`, `target: "branch"`, `bypass_actors: []`, shared branch rulesets, all `merge_queue` parameters, and `delete_branch_on_merge: true`. When `RULESET_AUDIT_TOKEN` is absent, the workflow skips `--verify` cleanly and writes a notice to `GITHUB_STEP_SUMMARY` explaining that `bypass_actors` and `delete_branch_on_merge` were not checked; administrators can also run `./tools/ci/apply_main_ruleset.sh --verify` manually with repository administrator `gh` credentials.

### Gated manual ruleset sync (`.github/workflows/ruleset-sync.yml`)

Live ruleset updates are never applied automatically on `push` to `main`. Instead, `.github/workflows/ruleset-sync.yml` provides a manual `workflow_dispatch`-only workflow with top-level `permissions: contents: read`, restricted to `refs/heads/main`, and gated behind the protected `ruleset-admin` GitHub Environment:

1. **One-time `ruleset-admin` GitHub Environment setup:**
   - Create the `ruleset-admin` environment in repository settings (**Settings → Environments → `ruleset-admin`**).
   - Restrict its **Deployment branches and tags** policy to **Selected branches** → `main` only.
   - Add `@Kaleaon` as a **Required reviewer** so every live apply requires explicit administrator approval before secrets are exposed.
   - Add an environment-scoped secret `RULESET_ADMIN_TOKEN` containing a fine-grained personal access token scoped to `Kaleaon/Linkpoint-Android` with Repository permission **Administration: Read and write** (never expose this token to pull request workflows or automatic push triggers).
2. **Initial admin bootstrap or post-merge sync procedure:**
   - Pull requests modifying `.github/rulesets/*.json` require `@Kaleaon` approval via `.github/CODEOWNERS` and `verify / Sensitive Path Gate`.
   - After merge (or during initial bootstrap), open **Actions → Ruleset Sync → Run workflow** on `main`:
     - Leave `dry_run: true` (default) to run `./tools/ci/apply_main_ruleset.sh --dry-run` without touching live GitHub settings or requiring environment approval.
     - Set `dry_run: false` to run dry-run validation followed by the `apply-rulesets` job inside the `ruleset-admin` environment.
   - Approve the pending `ruleset-admin` deployment as `@Kaleaon`. The workflow runs `./tools/ci/apply_main_ruleset.sh --repo "${GITHUB_REPOSITORY}"` and `./tools/ci/apply_main_ruleset.sh --repo "${GITHUB_REPOSITORY}" --verify` using `RULESET_ADMIN_TOKEN` (with `GITHUB_TOKEN` unset).
   - Confirm `.github/workflows/ruleset-drift-check.yml` passes both `--verify-effective` and `--verify` on `main`.
   - Alternatively, a repository administrator can perform initial bootstrap or sync directly from a local shell with `./tools/ci/apply_main_ruleset.sh --repo Kaleaon/Linkpoint-Android && ./tools/ci/apply_main_ruleset.sh --repo Kaleaon/Linkpoint-Android --verify`.

`tools/ci/check_repo_guardrails.sh` remains completely offline so pull requests from forks and local developer runs never depend on GitHub API access, and `.github/workflows/publish.yml` does not call live ruleset APIs so transient GitHub API outages cannot block release builds.

### Automated remote branch hygiene (`.github/workflows/branch-hygiene.yml`)

`.github/workflows/branch-hygiene.yml` automates remote branch cleanup using `tools/ci/prune_merged_branches.py` with top-level `permissions: contents: read`, job-scoped `contents: write` and `pull-requests: read`, and `concurrency: cancel-in-progress: false` so active deletion loops are never interrupted mid-run:

- **Daily schedule (`0 3 * * *`):** Runs live cleanup to delete already-merged `origin/stitch/*` branches (`--fetch`) and stale unmerged PR-less `origin/stitch/*` branches at least `500` commits behind `origin/main` (`--prune-stale-without-pr --min-commits-behind 500`).
- **Manual `workflow_dispatch`:** Exposes `dry_run` (default `true`), `prune_stale` (default `true`), and `min_commits_behind` (default `500`) so maintainers can preview eligible branches before rerunning with `dry_run: false`.
- **Protection & recovery log format:** `main`, `master`, `HEAD`, `stitch/pr-assets`, and all open pull request branches (verified fail-closed via the GitHub API) are always protected. Every run writes merged and stale candidate counts, full 40-character commit SHAs, and recovery commands to `GITHUB_STEP_SUMMARY` in the format:
  `Deleted origin/<branch> (sha=<40-char-sha>; recover with: git push origin <40-char-sha>:refs/heads/<branch>)`.

To run the same branch cleanup manually from the shell:

```sh
./tools/ci/prune_merged_branches.sh --dry-run   # preview merged remote branches to delete
./tools/ci/prune_merged_branches.sh             # delete already-merged stitch/* branches
python3 tools/ci/prune_merged_branches.py --prune-stale-without-pr --min-commits-behind 500 --dry-run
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

1. **Trigger** — runs on a 6-hour `schedule` (`0 */6 * * *`) whenever `main` has new non-docs changes since the latest `v2.0.0.*` release (changes that only touch Markdown (`**.md`) or `docs/**` are skipped).
   The workflow can also be run immediately at any time via manual `workflow_dispatch` from the Actions tab
   ("Publish Android release" → "Run workflow").
2. **`verify` job (`contents: read`)** — calls `./.github/workflows/reusable-verify.yml` (`assemble_apks: false`, `verify_mockgrid_oar: true`) before `build`, running repository guardrails, Filament `.filamat` freshness, unratcheted full-repository `spotlessCheck` (`-PspotlessRatchetFrom=none` on `schedule` and `workflow_dispatch` runs), `:core:test`, `:core:compileBenchmarkTestKotlin`, `:core:compileLiveTestKotlin`, `:mockgrid:test`, `:mockgrid:runOar`, `:app:verifyDesignTokensParity`, `:app:testNativeTexcomp`, `:app:testNativeJ2k`, `:app:testDebugUnitTest`, `:app:compileDebugAndroidTestKotlin`, `:app:checkDebugAarMetadata`, `:app:lintDebug`, and `:app:lintRelease`.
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
     `apksigner verify --min-sdk-version 29 --print-certs` (rejecting
     `CN=Android Debug` and the retired `debug.keystore` certificate),
     verifies native ABI parity, 16 KB alignment, and the 175 MiB
     (`183,500,800` bytes) unminified universal ARM (`arm64-v8a`,
     `armeabi-v7a`) release APK size ceiling via
     `tools/ci/verify_apk_native_alignment.py`, then
     packages and verifies `sha256sum -c` for:
     - `Linkpoint-<versionName>.apk` + `.sha256`
     - `Linkpoint-<versionName>-native-symbols.zip` + `.sha256` (extracted via
       `ndk.debugSymbolLevel = "FULL"` whenever unstripped native `.so`
       libraries are present; skipped cleanly when all bundled `.so` libraries
       are pre-stripped)
     and uploads them as a versioned workflow artifact
     (`release-apk-<run number>`).
4. **`release` job (`needs: [verify, build]`; scoped to `contents: write`, `attestations: write`, `id-token: write`)** —
   - Runs in an isolated workspace **without** checking out repository code
     or build scripts.
   - Downloads the build artifact and re-verifies `sha256sum -c` for the APK
     and optional native symbol archive (when present) before checking remote
     release state, so `release-guard` knows every expected asset filename and
     local byte size.
   - Inspects any existing `v2.0.0.<run number>` release via
     `gh release view --json isDraft,assets` and computes monotonic `is_latest`
     across published (`draft == false`) releases:
     - Skips publishing cleanly (exit 0) **only** when the release is already
       published (`isDraft == false`) and every expected asset exists remotely
       with a matching non-zero byte size.
     - Resumes publishing when the release is still a draft (`isDraft == true`,
       `release_state=draft`) or repairs missing/mismatched assets on a
       partially uploaded published release (`release_state=partial_published`).
   - Generates SLSA build provenance attestations for the APK and optional
     native symbol archive with `actions/attest-build-provenance@v4`.
   - Publishes atomically in three phases so `/releases/latest` never exposes
     an incomplete release to end users or the in-app updater:
     1. Creates a draft GitHub Release tagged `v2.0.0.<run number>` via
        `gh release create --draft` (or updates the title and release notes
        via `gh release edit` when resuming an existing draft).
     2. Uploads the APK, optional native symbol archive (when present), and
        their `.sha256` files via `gh release upload --clobber` inside a
        bounded 3-attempt retry loop with backoff, then queries
        `gh release view --json assets` to verify every expected filename is
        present with a matching byte size.
     3. Promotes the draft to published only after asset verification passes
        via `gh release edit --draft=false --latest=<is_latest>` (or updates
        `--latest` when repairing a `partial_published` release). Auto-generated
        notes list the commits and PRs in the release.

The newest build is always at:
<https://github.com/Kaleaon/Linkpoint-Android/releases/latest>

Every build ever published is at:
<https://github.com/Kaleaon/Linkpoint-Android/releases>

## Verifying a downloaded APK and native symbols

Download the release files and their matching `.sha256` checksum files from the
release page, then verify the SHA-256 checksums and GitHub Actions SLSA build
provenance attestations:

```sh
sha256sum -c Linkpoint-<versionName>.apk.sha256
gh attestation verify Linkpoint-<versionName>.apk --repo Kaleaon/Linkpoint-Android
```

If `Linkpoint-<versionName>-native-symbols.zip` is attached to the release,
verify it the same way:

```sh
sha256sum -c Linkpoint-<versionName>-native-symbols.zip.sha256
gh attestation verify Linkpoint-<versionName>-native-symbols.zip --repo Kaleaon/Linkpoint-Android
```

## Reading crash stack traces and symbolizing native crashes

Crash reports captured by `AutoBugReporter` (serialized via `BugReport` in
`core/src/main/kotlin/app/linkpoint/core/diagnostics/BugReportModels.kt`)
include `appVersion`, `abi`, `exceptionClass`, and `stackTrace`. Release APKs
are built unminified (`isMinifyEnabled = false`, `isShrinkResources = false`),
so managed Kotlin and Java stack traces in `BugReport.exceptionClass` and
`BugReport.stackTrace` are already readable and do not require deobfuscation.

For Android 11+ native exits (`BugReportSeverity.NATIVE_OR_ANR`), if the
matching release (`BugReport.appVersion`, for example `2.0.1`) includes
`Linkpoint-<versionName>-native-symbols.zip`, verify its checksum, unpack it,
and symbolize native frames for the report's `BugReport.abi` (for example
`arm64-v8a`) with `ndk-stack` or `llvm-symbolizer`:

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
`./gradlew :core:test :core:compileBenchmarkTestKotlin :core:compileLiveTestKotlin :mockgrid:test :app:verifyDesignTokensParity :app:testDebugUnitTest :app:checkDebugAarMetadata :app:checkReleaseAarMetadata :app:lintDebug :app:assembleDebug :app:assembleRelease :app:assembleDebugAndroidTest --write-verification-metadata pgp,sha256 --export-keys`,
restore `<key-servers enabled="false"/>` with group-scoped `<trusted-keys>` and
multi-OS `aapt2` SHA-256 digests, and re-verify with
`--dependency-verification=strict`), or Maven Central rate-limiting on a cold
cache (`gradle/actions/setup-gradle@v5` persists the Gradle wrapper
distribution, Maven artifacts, and `--build-cache` task outputs across runs
alongside `actions/cache@v5` for Android SDK `platforms;android-37.0` and
`build-tools;37.0.0`, while SDK licenses are re-accepted on every run;
re-run the workflow if an initial cold populate hits HTTP 429).
