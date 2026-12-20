# Slim Import Build (`import-build`) & Separated Test Suite (`tests-only`)

`Kaleaon/Linkpoint-Android` on `main` contains ~1,800 tracked files (production sources plus unit, Robolectric, instrumentation, live OpenSim, and benchmark test suites, CI/tooling scripts, and docs). External workspace importers that cap repositories at **1,000 files** truncate alphabetically mid-way through `app/src/test/`, dropping `core/` and root Gradle files (`settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `gradle/libs.versions.toml`).

To keep external importers working cleanly and keep app build work minimal without disrupting normal development or CI on `main`, this repository automatically maintains two companion branches mirrored from `main`:

- **`import-build`**: a clean, buildable, production-only tree strictly under 1,000 files (990 files after the bundled-animation pack consolidation below, canonical allowlist and exclusions in `tools/ci/import_build_manifest.py`).
- **`tests-only`**: all separated test suites, `testFixtures`, `liveTest`, `benchmarkTest`, `mockgrid`, and `test-vectors`, plus a deterministic `SYNC_MANIFEST.json` recording the exact `main` source SHA.

Both branches are explicitly protected from pruning in `.github/workflows/branch-hygiene.yml`, `.github/rulesets/sync-branches-protection.json`, and `tools/ci/prune_merged_branches.py`.

## Using `import-build`

Point any <1,000-file workspace importer at the **`import-build`** branch of `Kaleaon/Linkpoint-Android`.

### What is included vs. excluded
Selection is defined in one canonical allowlist (`tools/ci/import_build_manifest.py`):

- **Included (`<= 999` files):** `app/src/main/` (excluding `app/src/main/design-tokens/`), `app/src/debug/`, `core/src/main/`, `gradle/`, `materials/` (Filament `.mat` shader sources and `materials/include/*.glsl` headers, excluding `materials/README.md`), Filament material compilation helpers (`tools/compile_materials.sh`, `tools/ci/filament_matc.sha256`, `tools/ci/setup_filament_matc.sh`), and root/module build files (`settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `gradlew`, `gradlew.bat`, `app/build.gradle.kts`, `core/build.gradle.kts`, `LICENSE`, `.gitignore`, `.gitattributes`).
- **Explicit manifest exclusions (`IMPORT_BUILD_EXCLUDED_PREFIXES` / `IMPORT_BUILD_EXCLUDED_EXACT_FILES`):** `app/src/main/design-tokens/` (design-token generator/parity tasks are disabled in `import-build`) and `materials/README.md` (documentation not used by `matc`).
- **Excluded (kept separate from the app build):** `app/src/test/`, `app/src/androidTest/`, `app/src/benchmarkTest/`, `core/src/test/`, `core/src/testFixtures/`, `core/src/liveTest/`, `core/src/benchmarkTest/`, `core/src/settingsTest/`, `mockgrid/`, `test-vectors/`, `public/`, `.github/`, `.githooks/`, `tools/` (other than the three Filament material compilation files listed above), `docs/`, `.stitch/`, `.revyl/`, `.coderabbit.yaml`, `.editorconfig`.

### Lean builds (toolsets & checks separated from app build)
Gradle automatically detects when the workspace is a slim `import-build` checkout (absent `app/src/test/`, `core/src/test/`, and `mockgrid/` directories, or explicit `-Plinkpoint.importBuild=true`) and separates non-build toolsets and checks from building the app:

- Skips `:mockgrid`, Spotless/ktlint plugin configuration, and `installGitHooks` task wiring.
- Skips test-only, Robolectric SDK, `compose-ui-test-manifest`, and instrumentation dependencies, plus Gradle Managed Device (`pixel6Api34Atd`) setup.
- Skips design-token generator/parity tasks (`generateDesignTokens`, `verifyDesignTokensParity`), host native C++ test tasks, and Android Lint tasks (`lint*`, including `lintVitalRelease`) during APK assembly.
- Restricts debug native CMake builds (OpenJPEG, texcomp, voice APM) to `arm64-v8a` and `x86_64` by default (override with `-Plinkpoint.debugAbis=x86_64` or `-Plinkpoint.debugAbis=arm64-v8a` for single-ABI builds).
- Tunes `org.gradle.jvmargs` down to `-Xmx2560m` in the exported `import-build` `gradle.properties` (while `main` keeps `-Xmx5120m` for Android Lint and both keep `kotlin.daemon.jvmargs=-Xmx4g`) so parallel native CMake/clang and AAPT2 builds fit comfortably in 12 GB AI Studio containers.

Normal build tasks compile Filament `.mat` shaders at build time via `:app:compileFilamentMaterials` and package all 21 `assets/materials/*.filamat` bundles into the APK. Because compiled `.filamat` binaries are never committed to Git, assembling APKs requires the pinned Filament `matc` binary (matching `filament` in `gradle/libs.versions.toml`) to be available via `MATC`, `PATH`, or the cached toolchain installed by `./tools/ci/setup_filament_matc.sh` on Linux:

```sh
# Linux: install the verified pinned matc binary once
./tools/ci/setup_filament_matc.sh

./gradlew :core:compileKotlin :app:compileDebugKotlin --dependency-verification=strict
./gradlew :app:assembleDebug --dependency-verification=strict
./gradlew :app:assembleRelease --dependency-verification=strict
```

You can also run the same lean app-only build from a full `main` checkout by passing `-Plinkpoint.importBuild=true`:

```sh
./gradlew :app:assembleDebug -Plinkpoint.importBuild=true --dependency-verification=strict
```

### Reproducing the export locally

```sh
python3 tools/ci/export_sync_branches.py \
  --source-dir . \
  --output-dir /tmp/linkpoint-sync \
  --max-import-files 999
```

This writes `/tmp/linkpoint-sync/import-build` and `/tmp/linkpoint-sync/tests-only` (including `SYNC_MANIFEST.json`), prints per-directory file-count breakdowns, verifies all required Gradle build files are present, and fails if `import-build` exceeds 999 files.

### Consolidated vendored OpenJPEG (`app/src/main/cpp/third_party/openjpeg/`)
To preserve `import-build` file-budget headroom without introducing unverified external native binaries, OpenJPEG 2.5.3 is vendored as four files:

- `app/src/main/cpp/third_party/openjpeg/openjp2_amalgam.c` (deterministic amalgamation of all 22 OpenJPEG C translation units and internal headers)
- `app/src/main/cpp/third_party/openjpeg/openjpeg.h` (public OpenJPEG header)
- `app/src/main/cpp/third_party/openjpeg/opj_config.h` (pinned version configuration header)
- `app/src/main/cpp/third_party/openjpeg/LICENSE` (OpenJPEG BSD-2-Clause license)

To regenerate or upgrade OpenJPEG reproducibly from an upstream release archive (for example, `openjpeg-2.5.x`):

```sh
python3 tools/j2k/amalgamate_openjpeg.py \
  --source-dir /path/to/openjpeg-2.5.x/src/lib/openjp2 \
  --license /path/to/openjpeg-2.5.x/LICENSE \
  --version 2.5.x \
  --output-dir app/src/main/cpp/third_party/openjpeg

./gradlew :app:testNativeJ2k --dependency-verification=strict
./gradlew :app:assembleDebug :app:assembleRelease --dependency-verification=strict
python3 tools/ci/verify_apk_native_alignment.py app/build/outputs/apk/release/app-release.apk
```

`tools/j2k/amalgamate_openjpeg.py` lives under `tools/j2k/` (excluded from `import-build`), records the SHA-256 manifest of all upstream input files in the header of `openjp2_amalgam.c`, isolates file-local `static` symbols and macros across translation units, and preserves `LICENSE`.

### Consolidated bundled animations (`core/src/main/resources/avatar/anims.pack`)

The 27 bundled Second Life built-in `.anim` assets ship as one deterministic pack
(`anims.pack`, format v1: magic line, then per entry a
`<filename> <byte-length> <sha256-hex>` header, the raw bytes, and an LF separator),
parsed and digest-verified by `BundledAnims.kt`, instead of 27 individual files
counting against the 999-file budget. To regenerate after changing a bundled
animation, unpack or collect the `.anim` files into a directory and run:

```sh
python3 tools/avatar/pack_bundled_anims.py \
  --source-dir /path/to/anims \
  --output core/src/main/resources/avatar/anims.pack
python3 tools/avatar/pack_bundled_anims.py \
  --source-dir /path/to/anims \
  --verify core/src/main/resources/avatar/anims.pack
```

## Automated Mirroring Task (`sync-branches.yml`)

`.github/workflows/sync-branches.yml` keeps `import-build` and `tests-only` mirrored to `main`:

- **Triggers:**
  - Every push to `main` (with `cancel-in-progress: false` on the shared concurrency group so active runs complete instead of starving during PR merge bursts while GitHub Actions coalesces queued runs to at most one latest pending run).
  - A periodic catch-up schedule (`*/30 * * * *`, every 30 minutes) that is a fast no-op whenever the mirrored trees already match `main`.
  - Manual `workflow_dispatch` with `dry_run` (default `false`) and `verify_build` (default `false`).
- **Fast, decoupled mirroring:** The `sync-branches` mirror job runs only `tools/ci/export_sync_branches.py` (allowlist export, required-file & 999-file budget enforcement, linear parent commits, and `git push --atomic`), completing in seconds without duplicating the heavy Android SDK / Gradle / check pipeline that `.github/workflows/ci.yml` (`verify / Verify Gate`) already enforces on `main`.
- **Automated CI compile check (`reusable-verify.yml`):** The `import-build-compile` job in `.github/workflows/reusable-verify.yml` (gated by `preflight.outputs.import_build` and enforced by `verify / Verify Gate`) provisions Filament `matc` via `./.github/actions/setup-filament-matc`, exports the slim `import-build` tree via `tools/ci/export_sync_branches.py --max-import-files 999`, runs `./gradlew :core:compileKotlin :app:compileDebugKotlin :app:compileFilamentMaterials --dependency-verification=strict --build-cache --no-daemon --stacktrace` inside the exported directory, and verifies every `.mat` file in `materials/` produces a compiled `.filamat` bundle in `app/build/generated/assets/materials/`. It runs automatically on `main` pushes, manual `workflow_dispatch` runs, and pull requests modifying Gradle build files, `materials/`, `tools/compile_materials.sh`, `tools/ci/setup_filament_matc.sh`, `tools/ci/filament_matc.sha256`, `tools/ci/import_build_manifest.py`, `tools/ci/check_import_build_budget.py`, `tools/ci/export_sync_branches.py`, `.github/workflows/sync-branches.yml`, `.github/actions/setup-android-sdk/`, `.github/actions/setup-filament-matc/`, or shared CI workflows, catching broken `isImportBuild` Gradle guards, shader compilation regressions, or missing allowlist entries before merge.
- **Separate on-demand APK compile check:** Pass `verify_build=true` on `workflow_dispatch` in `sync-branches.yml` to run the separate `verify-import-build` job (provisions `matc` via `./.github/actions/setup-filament-matc`, runs `:app:assembleDebug` and `:app:assembleRelease` with `--dependency-verification=strict`, and verifies both APKs contain all compiled `assets/materials/*.filamat` bundles) against the exported tree without blocking routine mirroring.

## Using `tests-only` & Optional External Test Repo

`main` continues to contain all production and test code and runs the full CI verification suite (`.github/workflows/ci.yml` and `.github/workflows/opensim-live.yml`) on every pull request, merge queue entry, and push to `main`.

If you work from an `import-build` checkout and want to run the separated test suite locally, overlay `tests-only` onto `import-build` (Gradle automatically detects the restored test directories and re-enables test & check tasks):

```sh
rsync -a --exclude='.git' --exclude='SYNC_MANIFEST.json' /path/to/tests-only/ /path/to/import-build/
cd /path/to/import-build
./gradlew :core:test :mockgrid:test -Plinkpoint.jvmOnly=true --dependency-verification=strict
./gradlew :app:testNativeTexcomp :app:testNativeJ2k :app:testDebugUnitTest --dependency-verification=strict
```

### Optional external test repository sync
To also mirror `tests-only` to a separate GitHub repository's `main` branch (e.g. `Kaleaon/Linkpoint-Android-Tests`) after the atomic push to `origin` succeeds:

1. Set repository variable **`LINKPOINT_TESTS_REPO`** to `owner/repo`.
2. Set repository secret **`TESTS_REPO_TOKEN`** to a token with `contents: write` access on that repository.

When either value is unset (or on `--dry-run`), external repo mirroring is skipped gracefully and only `import-build` and `tests-only` on `origin` are updated.
