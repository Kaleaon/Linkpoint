#!/usr/bin/env bash
set -euo pipefail

# Compiles all Filament .mat shader sources in materials/ into mobile OpenGL + Vulkan .filamat
# bundles under app/src/main/assets/materials/.
#
# Required binary: Filament `matc` matching the project's Filament runtime version in
# gradle/libs.versions.toml.
# Download from: https://github.com/google/filament/releases/tag/v<version>
#   - Linux:   filament-v<version>-linux.tgz   -> filament/bin/matc (or run ./tools/ci/setup_filament_matc.sh)
#   - macOS:   filament-v<version>-mac.tgz     -> filament/bin/matc
#   - Windows: filament-v<version>-windows.tgz -> filament/bin/matc.exe
#
# Usage:
#   MATC=/path/to/matc ./tools/compile_materials.sh
#   # or if `matc` is already on your PATH:
#   ./tools/compile_materials.sh

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
MATC_BIN="${MATC:-$(command -v matc || true)}"
SRC_DIR="${ROOT_DIR}/materials"
INCLUDE_DIR="${SRC_DIR}/include"
OUT_DIR="${OUT_DIR:-${ROOT_DIR}/app/src/main/assets/materials}"
VERSIONS_TOML="${VERSIONS_TOML:-${ROOT_DIR}/gradle/libs.versions.toml}"

# Parse the pinned Filament version from gradle/libs.versions.toml before checking for matc.
FILAMENT_VERSION="$(sed -nE 's/^[[:space:]]*filament[[:space:]]*=[[:space:]]*"([0-9]+\.[0-9]+\.[0-9]+)".*/\1/p' "${VERSIONS_TOML}" | head -n 1)"
if [[ -z "${FILAMENT_VERSION}" ]]; then
    echo "ERROR: Could not parse filament version from ${VERSIONS_TOML}" >&2
    exit 1
fi

if [[ -z "${MATC_BIN}" || ! -x "${MATC_BIN}" ]]; then
    echo "ERROR: Filament 'matc' binary not found." >&2
    echo "Download Filament v${FILAMENT_VERSION} tools from https://github.com/google/filament/releases/tag/v${FILAMENT_VERSION}" >&2
    echo "(or on Linux run ./tools/ci/setup_filament_matc.sh)" >&2
    echo "and run: MATC=/path/to/filament/bin/matc ./tools/compile_materials.sh" >&2
    exit 1
fi

# Verify matc material format version matches the pinned Filament version in gradle/libs.versions.toml.
EXPECTED_MATC_VERSION="$(echo "${FILAMENT_VERSION}" | cut -d. -f2)"
MATC_VERSION_ERR="$(mktemp)"
ACTUAL_MATC_VERSION="$("${MATC_BIN}" --version 2>"${MATC_VERSION_ERR}" | tr -d '[:space:]' || true)"

if [[ "${ACTUAL_MATC_VERSION}" != "${EXPECTED_MATC_VERSION}" ]]; then
    echo "ERROR: matc material format version mismatch." >&2
    echo "  Expected matc material version: ${EXPECTED_MATC_VERSION} (for Filament ${FILAMENT_VERSION} in gradle/libs.versions.toml)" >&2
    echo "  Actual matc --version output:   ${ACTUAL_MATC_VERSION:-<empty>}" >&2
    if [[ -s "${MATC_VERSION_ERR}" ]]; then
        echo "  matc --version stderr:" >&2
        sed 's/^/    /' "${MATC_VERSION_ERR}" >&2
    fi
    rm -f "${MATC_VERSION_ERR}"
    echo "Download Filament v${FILAMENT_VERSION} from https://github.com/google/filament/releases/tag/v${FILAMENT_VERSION}" >&2
    exit 1
fi
rm -f "${MATC_VERSION_ERR}"

# Verify exact major.minor.patch Filament release version via companion .filament-version stamp
# (written by tools/ci/setup_filament_matc.sh), MATC_FILAMENT_VERSION env var, or path segment.
MATC_DIR="$(cd "$(dirname "${MATC_BIN}")" && pwd)"
ACTUAL_FILAMENT_VERSION=""
VERSION_SOURCE=""
for candidate in "${MATC_DIR}/.filament-version" "${MATC_DIR}/../.filament-version" "${MATC_DIR}/../../.filament-version"; do
    if [[ -f "${candidate}" ]]; then
        ACTUAL_FILAMENT_VERSION="$(tr -d '[:space:]' < "${candidate}")"
        VERSION_SOURCE="${candidate}"
        break
    fi
done

if [[ -z "${VERSION_SOURCE}" ]]; then
    if [[ -n "${MATC_FILAMENT_VERSION:-}" ]]; then
        ACTUAL_FILAMENT_VERSION="$(printf '%s' "${MATC_FILAMENT_VERSION}" | tr -d '[:space:]')"
        VERSION_SOURCE="MATC_FILAMENT_VERSION"
    elif [[ "${MATC_BIN}" =~ filament-v?([0-9]+\.[0-9]+\.[0-9]+) ]]; then
        ACTUAL_FILAMENT_VERSION="${BASH_REMATCH[1]}"
        VERSION_SOURCE="${MATC_BIN}"
    fi
fi

if [[ -n "${VERSION_SOURCE}" ]]; then
    if [[ "${ACTUAL_FILAMENT_VERSION}" != "${FILAMENT_VERSION}" ]]; then
        echo "ERROR: Exact Filament version mismatch detected via ${VERSION_SOURCE}." >&2
        echo "  Expected Filament version: ${FILAMENT_VERSION} (from gradle/libs.versions.toml)" >&2
        echo "  Actual matc version:       ${ACTUAL_FILAMENT_VERSION:-<empty>}" >&2
        echo "Reinstall Filament v${FILAMENT_VERSION} (./tools/ci/setup_filament_matc.sh) and retry." >&2
        exit 1
    fi
elif [[ "${CI:-}" == "true" || "${REQUIRE_EXACT_FILAMENT_VERSION:-}" == "1" ]]; then
    echo "ERROR: Unable to verify exact Filament release version for ${MATC_BIN}." >&2
    echo "  Expected Filament version: ${FILAMENT_VERSION} (from gradle/libs.versions.toml)." >&2
    echo "  Ensure the toolchain directory contains a .filament-version stamp file or use ./tools/ci/setup_filament_matc.sh." >&2
    exit 1
else
    echo "WARNING: Could not verify exact Filament release version for ${MATC_BIN} (only material version ${ACTUAL_MATC_VERSION} was verified; expected Filament ${FILAMENT_VERSION})." >&2
fi

mkdir -p "${OUT_DIR}"

TMP_DIR="$(mktemp -d)"
cleanup() {
    rm -rf "${TMP_DIR}"
}
trap cleanup EXIT

# Expand `//!include <file>` directives from materials/include/ into a temporary .mat file.
expand_includes() {
    local src_file="$1"
    local dst_file="$2"
    : > "${dst_file}"
    while IFS= read -r line || [[ -n "${line}" ]]; do
        if [[ "${line}" =~ ^[[:space:]]*//!include[[:space:]]+([^[:space:]]+)[[:space:]]*$ ]]; then
            local inc_name="${BASH_REMATCH[1]}"
            local inc_path="${INCLUDE_DIR}/${inc_name}"
            if [[ ! -f "${inc_path}" ]]; then
                echo "ERROR: Include file '${inc_path}' referenced by '${src_file}' not found." >&2
                exit 1
            fi
            cat "${inc_path}" >> "${dst_file}"
            printf '\n' >> "${dst_file}"
        else
            printf '%s\n' "${line}" >> "${dst_file}"
        fi
    done < "${src_file}"
}

echo "Using matc: ${MATC_BIN} (material version ${ACTUAL_MATC_VERSION}, Filament ${FILAMENT_VERSION})"

shopt -s nullglob
mat_files=("${SRC_DIR}"/*.mat)
if [[ ${#mat_files[@]} -eq 0 ]]; then
    echo "ERROR: No .mat files found in ${SRC_DIR}" >&2
    exit 1
fi

for mat in "${mat_files[@]}"; do
    base="$(basename "${mat}" .mat)"
    expanded="${TMP_DIR}/${base}.mat"
    out="${OUT_DIR}/${base}.filamat"
    expand_includes "${mat}" "${expanded}"
    echo "Compiling ${base}.mat -> ${out}"
    "${MATC_BIN}" \
        --platform=mobile \
        --api=opengl \
        --api=vulkan \
        --optimize-size \
        --output="${out}" \
        "${expanded}"
done

echo "Done. Compiled ${#mat_files[@]} material bundles into ${OUT_DIR}."
