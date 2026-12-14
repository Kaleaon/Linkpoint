# Filament Material Shaders (`.mat` → `.filamat`)

## Canonical Sources & Mandatory Pre-Compilation (`matc`)

All canonical Filament `.mat` shader sources live in `materials/` (with shared GLSL includes in `materials/include/`). Every shader is pre-compiled offline with the Filament `matc` version pinned in `gradle/libs.versions.toml` (`--platform=mobile --api=opengl --api=vulkan --optimize-size`) into `app/src/main/assets/materials/<name>.filamat` so Android devices load both OpenGL ES and Vulkan shaders in 0–12 ms without cold on-device shader compilation stalls.

Whenever you add or modify a `.mat` file in `materials/` (or an include in `materials/include/`), or bump `filament` in `gradle/libs.versions.toml`, you **must** re-compile and commit the updated `.filamat` binaries before opening a PR. Both `.github/workflows/ci.yml` and `.github/workflows/publish.yml` resolve the pinned version via `./tools/ci/setup_filament_matc.sh` (verified against `tools/ci/filament_matc.sha256`), run `./tools/compile_materials.sh`, and fail the build via `git diff --exit-code -- app/src/main/assets/materials` if any `.filamat` asset is missing or stale.

On Linux, install the exact pinned `matc` binary automatically:

```bash
./tools/ci/setup_filament_matc.sh
```

Or download Filament **v`<version>`** (matching `filament` in `gradle/libs.versions.toml`) from the official GitHub Releases (`https://github.com/google/filament/releases`):

- Linux: `filament-v<version>-linux.tgz`
- macOS: `filament-v<version>-mac.tgz`
- Windows: `filament-v<version>-windows.tgz`

Then run:

```bash
MATC=/path/to/filament-v<version>/filament/bin/matc ./tools/compile_materials.sh
```

`tools/compile_materials.sh` automatically verifies that `matc --version` (and the companion `.filament-version` stamp when present) matches the Filament version pinned in `gradle/libs.versions.toml` and expands `//!include <file>` directives from `materials/include/` before invoking `matc`.

## Runtime Fallback (`filamat-android`)

Linkpoint Android also bundles `com.google.android.filament:filamat-android` (version pinned via `filament` in `gradle/libs.versions.toml`) via `MobileMaterialCompiler` (`app/src/main/kotlin/app/linkpoint/viewer/world/MobileMaterialCompiler.kt`) strictly as a fallback when a precompiled `.filamat` asset is absent. In normal builds all shaders load directly from precompiled `.filamat` assets in `app/src/main/assets/materials/`, and load timings are visible in **More → Diagnostics & bug reports**.
