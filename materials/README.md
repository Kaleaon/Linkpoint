# Filament Material Shaders (`.mat` → `.filamat`)

## Canonical Sources & Build-Time Compilation (`matc`)

All canonical Filament `.mat` shader sources live in `materials/` (with shared GLSL includes in `materials/include/`). Gradle compiles every shader at build time via `:app:compileFilamentMaterials` using the Filament `matc` version pinned in `gradle/libs.versions.toml` (`--platform=mobile --api=opengl --api=vulkan --optimize-size`) into `app/build/generated/assets/materials/<name>.filamat` and packages them into `assets/materials/<name>.filamat` in every APK so Android devices load both OpenGL ES and Vulkan shaders in 0–12 ms without cold on-device shader compilation stalls.

Compiled `.filamat` binaries are **not** committed to Git (`app/src/main/assets/materials/*.filamat` is git-ignored). Whenever you add or modify a `.mat` file in `materials/` (or an include in `materials/include/`), or bump `filament` in `gradle/libs.versions.toml`, edit the text source files and run Gradle (`./gradlew :app:compileFilamentMaterials`, `./gradlew :app:testDebugUnitTest`, or `./gradlew :app:assembleDebug`). Both `.github/workflows/ci.yml` and `.github/workflows/publish.yml` provision the pinned `matc` binary via `./.github/actions/setup-filament-matc` (backed by `./tools/ci/setup_filament_matc.sh` and verified against `tools/ci/filament_matc.sha256`) before invoking Gradle.

On Linux, install the exact pinned `matc` binary automatically:

```bash
./tools/ci/setup_filament_matc.sh
```

Or download Filament **v`<version>`** (matching `filament` in `gradle/libs.versions.toml`) from the official GitHub Releases (`https://github.com/google/filament/releases`):

- Linux: `filament-v<version>-linux.tgz`
- macOS: `filament-v<version>-mac.tgz`
- Windows: `filament-v<version>-windows.tgz`

`:app:compileFilamentMaterials` resolves `matc` automatically from `MATC`, `PATH`, or the cached path produced by `./tools/ci/setup_filament_matc.sh`. You can also invoke the compiler script directly (optionally overriding `OUT_DIR`):

```bash
MATC=/path/to/filament-v<version>/filament/bin/matc OUT_DIR=/tmp/materials ./tools/compile_materials.sh
```

`tools/compile_materials.sh` automatically verifies that `matc --version` (and the companion `.filament-version` stamp when present) matches the Filament version pinned in `gradle/libs.versions.toml` and expands `//!include <file>` directives from `materials/include/` before invoking `matc`.

## Runtime Fallback (`filamat-android`)

Linkpoint Android also bundles `com.google.android.filament:filamat-android` (version pinned via `filament` in `gradle/libs.versions.toml`) via `MobileMaterialCompiler` (`app/src/main/kotlin/app/linkpoint/viewer/world/MobileMaterialCompiler.kt`) strictly as a fallback when a precompiled `.filamat` asset is absent. In normal builds all shaders load directly from build-time compiled `.filamat` assets packaged at `assets/materials/`, and load timings are visible in **More → Diagnostics & bug reports**.
