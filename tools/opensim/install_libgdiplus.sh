#!/usr/bin/env bash
# Installs libgdiplus for OpenSim with noninteractive apt-get, Acquire::Retries,
# and a bounded exponential-backoff retry loop (max 3 attempts; 5s and 15s delays).
#
# Short-circuits with zero network calls when `ldconfig -p` already reports gdiplus,
# matching the runtime check in tools/opensim/live.py.
#
# Restricts `apt-get update` to official Ubuntu archive sources when available
# (DEB822 ubuntu.sources or legacy sources.list) so third-party APT repository
# outages in /etc/apt/sources.list.d/ cannot block libgdiplus installation.

set -euo pipefail

MAX_ATTEMPTS=3
RETRY_DELAYS=(5 15)
APT_UBUNTU_SOURCES_FILE="${APT_UBUNTU_SOURCES_FILE-/etc/apt/sources.list.d/ubuntu.sources}"
APT_LEGACY_SOURCES_FILE="${APT_LEGACY_SOURCES_FILE-/etc/apt/sources.list}"

has_libgdiplus() {
    local ldconfig_out
    ldconfig_out="$(PATH="${PATH}:/usr/sbin:/sbin" ldconfig -p 2>/dev/null || true)"
    [[ "${ldconfig_out}" == *gdiplus* ]]
}

if has_libgdiplus; then
    echo "[install_libgdiplus] libgdiplus is already registered in ldconfig; skipping apt-get."
    exit 0
fi

if [[ "$(id -u)" -eq 0 ]]; then
    APT_PREFIX=(env DEBIAN_FRONTEND=noninteractive)
elif command -v sudo >/dev/null 2>&1; then
    APT_PREFIX=(sudo env DEBIAN_FRONTEND=noninteractive)
else
    echo "[install_libgdiplus] ERROR: root privileges or sudo are required to install libgdiplus." >&2
    exit 1
fi

APT_UPDATE_ARGS=(-o Acquire::Retries=3)
if [[ -n "${APT_UBUNTU_SOURCES_FILE}" && -f "${APT_UBUNTU_SOURCES_FILE}" && -s "${APT_UBUNTU_SOURCES_FILE}" ]]; then
    APT_UPDATE_ARGS+=(
        -o "Dir::Etc::sourcelist=${APT_UBUNTU_SOURCES_FILE}"
        -o "Dir::Etc::sourceparts=-"
        -o "APT::Get::List-Cleanup=0"
    )
    echo "[install_libgdiplus] Isolating apt-get update to ${APT_UBUNTU_SOURCES_FILE}."
elif [[ -n "${APT_LEGACY_SOURCES_FILE}" && -f "${APT_LEGACY_SOURCES_FILE}" && -s "${APT_LEGACY_SOURCES_FILE}" ]] \
    && grep -Eq '^[[:space:]]*deb([[:space:]]|\[)' "${APT_LEGACY_SOURCES_FILE}" 2>/dev/null; then
    APT_UPDATE_ARGS+=(
        -o "Dir::Etc::sourcelist=${APT_LEGACY_SOURCES_FILE}"
        -o "Dir::Etc::sourceparts=-"
        -o "APT::Get::List-Cleanup=0"
    )
    echo "[install_libgdiplus] Isolating apt-get update to ${APT_LEGACY_SOURCES_FILE}."
else
    echo "[install_libgdiplus] No official Ubuntu APT source file found; falling back to default apt-get sources."
fi

last_rc=0
for ((attempt = 1; attempt <= MAX_ATTEMPTS; attempt++)); do
    echo "[install_libgdiplus] Attempt ${attempt}/${MAX_ATTEMPTS}: running apt-get update and installing libgdiplus..."

    rc=0
    "${APT_PREFIX[@]}" apt-get "${APT_UPDATE_ARGS[@]}" update || rc=$?
    if [[ "${rc}" -eq 0 ]]; then
        "${APT_PREFIX[@]}" apt-get -o Acquire::Retries=3 install -y --no-install-recommends --fix-missing libgdiplus || rc=$?
    fi

    if [[ "${rc}" -eq 0 ]]; then
        last_rc=0
        break
    fi

    last_rc="${rc}"
    if [[ "${attempt}" -lt "${MAX_ATTEMPTS}" ]]; then
        delay="${RETRY_DELAYS[$((attempt - 1))]}"
        echo "[install_libgdiplus] WARNING: attempt ${attempt}/${MAX_ATTEMPTS} failed with exit code ${rc}; retrying in ${delay}s..." >&2
        sleep "${delay}"
    else
        echo "[install_libgdiplus] ERROR: attempt ${attempt}/${MAX_ATTEMPTS} failed with exit code ${rc}; no retries remaining." >&2
    fi
done

if [[ "${last_rc}" -ne 0 ]]; then
    echo "[install_libgdiplus] ERROR: failed to install libgdiplus after ${MAX_ATTEMPTS} attempts (last exit code: ${last_rc})." >&2
    exit "${last_rc}"
fi

if ! has_libgdiplus; then
    echo "[install_libgdiplus] ERROR: apt-get install succeeded, but 'ldconfig -p' still does not list gdiplus." >&2
    exit 1
fi

echo "[install_libgdiplus] OK: libgdiplus is installed and registered in ldconfig."
