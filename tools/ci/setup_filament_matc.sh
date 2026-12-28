#!/usr/bin/env bash
# Resolves and installs the Linux Filament `matc` toolchain pinned by
# gradle/libs.versions.toml, verified against tools/ci/filament_matc.sha256.
#
# Usage:
#   ./tools/ci/setup_filament_matc.sh --resolve
#       Prints resolved version, sha256, cache_key, and dir, and writes them to
#       $GITHUB_OUTPUT when running in GitHub Actions.
#   ./tools/ci/setup_filament_matc.sh
#       Downloads, verifies SHA-256, extracts `matc` into the resolved dir, and
#       writes a companion `.filament-version` stamp file.

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"
VERSIONS_TOML="${VERSIONS_TOML:-${REPO_ROOT}/gradle/libs.versions.toml}"
MANIFEST_FILE="${MANIFEST_FILE:-${SCRIPT_DIR}/filament_matc.sha256}"

MODE="install"
while [[ $# -gt 0 ]]; do
    case "$1" in
        --resolve)
            MODE="resolve"
            shift
            ;;
        -h|--help)
            echo "Usage: $0 [--resolve]"
            exit 0
            ;;
        *)
            echo "ERROR: Unknown argument: $1" >&2
            echo "Usage: $0 [--resolve]" >&2
            exit 1
            ;;
    esac
done

if [[ ! -f "${VERSIONS_TOML}" ]]; then
    echo "ERROR: Version catalog not found at ${VERSIONS_TOML}" >&2
    exit 1
fi

if [[ ! -f "${MANIFEST_FILE}" ]]; then
    echo "ERROR: Checksum manifest not found at ${MANIFEST_FILE}" >&2
    exit 1
fi

FILAMENT_VERSION="$(sed -nE 's/^[[:space:]]*filament[[:space:]]*=[[:space:]]*"([0-9]+\.[0-9]+\.[0-9]+)".*/\1/p' "${VERSIONS_TOML}" | head -n 1)"
if [[ -z "${FILAMENT_VERSION}" ]]; then
    echo "ERROR: Could not parse filament version (major.minor.patch) from ${VERSIONS_TOML}" >&2
    exit 1
fi

ARCHIVE_NAME="filament-v${FILAMENT_VERSION}-linux.tgz"
EXPECTED_SHA256="$(awk -v target="${ARCHIVE_NAME}" '
    /^[[:space:]]*#/ || /^[[:space:]]*$/ { next }
    $2 == target { print $1; exit }
' "${MANIFEST_FILE}")"

if [[ -z "${EXPECTED_SHA256}" ]]; then
    cat >&2 <<EOF
ERROR: No SHA-256 entry found for '${ARCHIVE_NAME}' in ${MANIFEST_FILE}.
gradle/libs.versions.toml pins filament = "${FILAMENT_VERSION}".
To complete this Filament upgrade:
  1. Download ${ARCHIVE_NAME} from https://github.com/google/filament/releases/tag/v${FILAMENT_VERSION}
     and add its SHA-256 digest to tools/ci/filament_matc.sha256.
  2. Recompile all .filamat assets with:
       ./tools/ci/setup_filament_matc.sh
       MATC="\${RUNNER_TEMP:-/tmp}/filament-${FILAMENT_VERSION}/filament/bin/matc" ./tools/compile_materials.sh
  3. Commit the updated manifest and app/src/main/assets/materials/*.filamat files.
EOF
    exit 1
fi

if [[ ! "${EXPECTED_SHA256}" =~ ^[0-9a-f]{64}$ ]]; then
    echo "ERROR: Invalid SHA-256 digest '${EXPECTED_SHA256}' for '${ARCHIVE_NAME}' in ${MANIFEST_FILE}" >&2
    exit 1
fi

FILAMENT_DIR="${FILAMENT_INSTALL_DIR:-${RUNNER_TEMP:-/tmp}/filament-${FILAMENT_VERSION}}"
GLIBC_VERSION="$(getconf GNU_LIBC_VERSION 2>/dev/null | awk '{print $2}' || true)"
GLIBC_VERSION="${GLIBC_VERSION:-unknown}"
CACHE_KEY="filament-matc-linux-${FILAMENT_VERSION}-${EXPECTED_SHA256:0:8}-glibc-${GLIBC_VERSION}"
MATC_BIN="${FILAMENT_DIR}/filament/bin/matc"
STAMP_FILE="${FILAMENT_DIR}/.filament-version"

if [[ "${MODE}" == "resolve" ]]; then
    if [[ -n "${GITHUB_OUTPUT:-}" ]]; then
        {
            echo "version=${FILAMENT_VERSION}"
            echo "sha256=${EXPECTED_SHA256}"
            echo "cache_key=${CACHE_KEY}"
            echo "dir=${FILAMENT_DIR}"
        } >> "${GITHUB_OUTPUT}"
    fi
    echo "version=${FILAMENT_VERSION}"
    echo "sha256=${EXPECTED_SHA256}"
    echo "cache_key=${CACHE_KEY}"
    echo "dir=${FILAMENT_DIR}"
    exit 0
fi

if [[ -x "${MATC_BIN}" && -f "${STAMP_FILE}" ]]; then
    EXISTING_VERSION="$(tr -d '[:space:]' < "${STAMP_FILE}")"
    if [[ "${EXISTING_VERSION}" == "${FILAMENT_VERSION}" ]] && "${MATC_BIN}" --version >/dev/null 2>&1; then
        echo "Filament v${FILAMENT_VERSION} matc already installed at ${MATC_BIN}"
        exit 0
    fi
fi

FILAMENT_URL="https://github.com/google/filament/releases/download/v${FILAMENT_VERSION}/${ARCHIVE_NAME}"
FILAMENT_TGZ="${FILAMENT_DIR}/${ARCHIVE_NAME}"

mkdir -p "${FILAMENT_DIR}"
cleanup_archive() {
    rm -f "${FILAMENT_TGZ}"
}
trap cleanup_archive EXIT

echo "Downloading Filament v${FILAMENT_VERSION} (${ARCHIVE_NAME})..."
curl -fsSL -o "${FILAMENT_TGZ}" "${FILAMENT_URL}"
echo "${EXPECTED_SHA256}  ${FILAMENT_TGZ}" | sha256sum -c -
rm -rf "${FILAMENT_DIR}/filament" "${FILAMENT_DIR}/compat" "${STAMP_FILE}"
tar -xzf "${FILAMENT_TGZ}" -C "${FILAMENT_DIR}"
rm -f "${FILAMENT_TGZ}"

if [[ ! -x "${MATC_BIN}" ]]; then
    echo "ERROR: Expected executable matc at ${MATC_BIN} after extracting ${ARCHIVE_NAME}" >&2
    exit 1
fi

install_glibc243_libm_compat() {
    local real_libm
    real_libm="$(ldd "${MATC_BIN}" 2>/dev/null | awk '/libm\.so\.6/ { print $3; exit }' || true)"
    if [[ -z "${real_libm}" || ! -r "${real_libm}" ]]; then
        for candidate in /lib/x86_64-linux-gnu/libm.so.6 /lib/aarch64-linux-gnu/libm.so.6 /lib64/libm.so.6; do
            if [[ -r "${candidate}" ]]; then
                real_libm="${candidate}"
                break
            fi
        done
    fi
    if [[ -z "${real_libm}" || ! -r "${real_libm}" ]]; then
        echo "ERROR: Could not locate host libm.so.6 to build GLIBC_2.43 compatibility shim." >&2
        return 1
    fi

    local cc_bin="${CC:-$(command -v cc || command -v gcc || true)}"
    if [[ -z "${cc_bin}" ]]; then
        echo "ERROR: C compiler (cc/gcc) not found; cannot build GLIBC_2.43 libm compatibility shim for matc." >&2
        return 1
    fi

    local compat_dir="${FILAMENT_DIR}/compat"
    local build_tmp
    build_tmp="$(mktemp -d)"
    mkdir -p "${compat_dir}"

    cat > "${build_tmp}/libm_compat.c" <<'EOF'
#include <math.h>

float asinf_243(float x) { return (float)asin((double)x); }
float acosf_243(float x) { return (float)acos((double)x); }
float atan2f_243(float y, float x) { return (float)atan2((double)y, (double)x); }
float sinhf_243(float x) { return (float)sinh((double)x); }
float coshf_243(float x) { return (float)cosh((double)x); }
float acoshf_243(float x) { return (float)acosh((double)x); }
float atanhf_243(float x) { return (float)atanh((double)x); }
float sqrtf_243(float x) { return (float)sqrt((double)x); }

__asm__(".symver asinf_243, asinf@@GLIBC_2.43");
__asm__(".symver acosf_243, acosf@@GLIBC_2.43");
__asm__(".symver atan2f_243, atan2f@@GLIBC_2.43");
__asm__(".symver sinhf_243, sinhf@@GLIBC_2.43");
__asm__(".symver coshf_243, coshf@@GLIBC_2.43");
__asm__(".symver acoshf_243, acoshf@@GLIBC_2.43");
__asm__(".symver atanhf_243, atanhf@@GLIBC_2.43");
__asm__(".symver sqrtf_243, sqrtf@@GLIBC_2.43");
EOF

    cat > "${build_tmp}/libm_compat.map" <<'EOF'
GLIBC_2.2.5 { };
GLIBC_2.27 { };
GLIBC_2.29 { };
GLIBC_2.43 {
  global:
    asinf; acosf; atan2f; sinhf; coshf; acoshf; atanhf; sqrtf;
};
EOF

    echo "Building GLIBC_2.43 libm.so.6 auxiliary filter shim for matc (host glibc ${GLIBC_VERSION})..."
    "${cc_bin}" -shared -fPIC -O2 -nostdlib \
        "${build_tmp}/libm_compat.c" \
        -Wl,-soname,libm.so.6 \
        -Wl,-f,"${real_libm}" \
        -Wl,--version-script="${build_tmp}/libm_compat.map" \
        -o "${compat_dir}/libm.so.6"
    rm -rf "${build_tmp}"

    mv "${MATC_BIN}" "${MATC_BIN}.real"
    cat > "${MATC_BIN}" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
WRAPPER_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
export LD_LIBRARY_PATH="${WRAPPER_DIR}/../../compat${LD_LIBRARY_PATH:+:${LD_LIBRARY_PATH}}"
exec "${WRAPPER_DIR}/matc.real" "$@"
EOF
    chmod +x "${MATC_BIN}"
}

MATC_PROBE_ERR="$(mktemp)"
if ! "${MATC_BIN}" --version >/dev/null 2>"${MATC_PROBE_ERR}"; then
    if grep -q "libm\.so\.6: version \`GLIBC_2\.43' not found" "${MATC_PROBE_ERR}"; then
        rm -f "${MATC_PROBE_ERR}"
        install_glibc243_libm_compat
        if ! "${MATC_BIN}" --version >/dev/null; then
            echo "ERROR: matc still failed to execute after installing GLIBC_2.43 libm compatibility shim." >&2
            exit 1
        fi
    else
        echo "ERROR: Installed matc failed to execute:" >&2
        cat "${MATC_PROBE_ERR}" >&2
        rm -f "${MATC_PROBE_ERR}"
        exit 1
    fi
else
    rm -f "${MATC_PROBE_ERR}"
fi

printf '%s\n' "${FILAMENT_VERSION}" > "${STAMP_FILE}"
echo "Installed Filament v${FILAMENT_VERSION} matc at ${MATC_BIN}"
