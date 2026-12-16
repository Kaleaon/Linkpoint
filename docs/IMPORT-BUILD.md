# Slim Import Build (`import-build`) & Separated Test Suite (`tests-only`)

`Kaleaon/Linkpoint-Android` on `main` contains ~1,800 tracked files (production sources plus unit, Robolectric, instrumentation, live OpenSim, and benchmark test suites). External workspace importers that cap repositories at **1,000 files** truncate alphabetically mid-way through `app/src/test/`, dropping `core/` and root Gradle files (`settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `gradle/libs.versions.toml`).

To keep external importers working cleanly without disrupting normal development or CI on `main`, this repository automatically maintains two companion branches from `main`:

- **`import-build`**: a clean, buildable, production-only tree strictly under 1,000 files (~850 files).
- **`tests-only`**: all separated test suites, `testFixtures`, `liveTest`, `benchmarkTest`, `mockgrid`, protocol test vectors, and OpenSim/J2K test harnesses.

Both branches are explicitly protected from pruning in `.github/workflows/branch-hygiene.yml` and `tools/ci/prune_merged_branches.py`.

## Using `import-build`

Point any <1,000-file workspace importer at the **`import-build`** branch of `Kaleaon/Linkpoint-Android`.

### What is included vs. excluded
- **Included:** `app/src/main/`, `app/src/debug/`, `core/src/main/`, `materials/`, root and module Gradle files (`settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `gradle/`, `gradlew`, `core/build.gradle.kts`, `app/build.gradle.kts`), and project docs.
- **Excluded:** `app/src/test/`, `app/src/androidTest/`, `app/src/benchmarkTest/`, `core/src/test/`, `core/src/testFixtures/`, `core/src/liveTest/`, `core/src/benchmarkTest/`, `mockgrid/`, `test-vectors/`, `public/`, `.github/`, `.githooks/`, `scripts/`, `tools/ci/`, `tools/opensim/`, `tools/j2k/`.

### Building `import-build`
Gradle automatically detects absent test directories and `:mockgrid`, so normal build tasks work out of the box on `import-build`:

```sh
./gradlew :core:compileKotlin :app:compileDebugKotlin --dependency-verification=strict
./gradlew :app:assembleDebug --dependency-verification=strict
```

You can also simulate an import-only build from a full `main` checkout by passing `-Plinkpoint.importBuild=true`:

```sh
./gradlew :core:compileKotlin :app:compileDebugKotlin -Plinkpoint.importBuild=true --dependency-verification=strict
```

### Reproducing the slim export locally

```sh
./scripts/export-import-build.sh --output /tmp/linkpoint-import-build
```

The script prints a directory-level file-count breakdown, verifies all required Gradle build files are present, and fails if the exported tree reaches 1,000 files.

## Using `tests-only` & Optional External Test Repo

`main` continues to contain all production and test code and runs the full CI verification suite (`.github/workflows/ci.yml` and `.github/workflows/opensim-live.yml`) on every pull request, merge queue entry, and push to `main`.

If you work from an `import-build` checkout and want to run the separated test suite locally, overlay `tests-only` onto `import-build`:

```sh
rsync -a --exclude='.git' --exclude='README.md' /path/to/tests-only/ /path/to/import-build/
cd /path/to/import-build
./gradlew :core:test :mockgrid:test -Plinkpoint.jvmOnly=true --dependency-verification=strict
./gradlew :app:testNativeTexcomp :app:testNativeJ2k :app:testDebugUnitTest --dependency-verification=strict
```

To reproduce the test-suite export locally:

```sh
./scripts/export-test-suite.sh --output /tmp/linkpoint-tests-only
```

### Optional external test repository sync
`.github/workflows/sync-import-build.yml` runs on every push to `main` (and manual `workflow_dispatch`) to rebuild, compile-verify, and force-update `import-build` and `tests-only`.

To also mirror `tests-only` to a separate GitHub repository (e.g. `Kaleaon/Linkpoint-Android-Tests`):
1. Set repository variable **`LINKPOINT_TESTS_REPO`** to `owner/repo`.
2. Set repository secret **`TESTS_REPO_TOKEN`** to a token with `contents: write` access on that repository.

When either value is unset, external repo sync is skipped gracefully and only the `tests-only` branch is updated.
