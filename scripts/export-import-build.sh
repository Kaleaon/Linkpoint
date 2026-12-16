#!/usr/bin/env bash
# Materializes a clean, buildable, production-only Linkpoint-Android tree with
# strictly fewer than 1,000 tracked files (suitable for external importers that
# truncate workspaces above 1,000 files).
#
# Usage:
#   ./scripts/export-import-build.sh --output <dir> [--source <dir>] [--max-files 999]

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DEFAULT_SOURCE="$(cd "$SCRIPT_DIR/.." && pwd)"

SOURCE_DIR="$DEFAULT_SOURCE"
OUTPUT_DIR=""
MAX_FILES=999

usage() {
    cat <<'EOF'
Usage: export-import-build.sh --output <dir> [--source <dir>] [--max-files <N>]

Materializes a clean, production-only Linkpoint-Android tree containing strictly
fewer than 1,000 files (default ceiling: 999).

Options:
  --output <dir>     Destination directory for the exported slim tree (required).
                     Existing contents are replaced cleanly.
  --source <dir>     Source repository directory (default: repo root).
  --max-files <N>    Maximum allowed file count (default: 999; must be < 1000).
  -h, --help         Show this help message.
EOF
}

while [ "$#" -gt 0 ]; do
    case "$1" in
        --output)
            OUTPUT_DIR="${2:-}"
            shift 2
            ;;
        --source)
            SOURCE_DIR="${2:-}"
            shift 2
            ;;
        --max-files)
            MAX_FILES="${2:-}"
            shift 2
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        *)
            echo "export-import-build error: unknown argument '$1'" >&2
            usage >&2
            exit 2
            ;;
    esac
done

if [ -z "$OUTPUT_DIR" ]; then
    echo "export-import-build error: --output <dir> is required." >&2
    usage >&2
    exit 2
fi

if ! [[ "$MAX_FILES" =~ ^[0-9]+$ ]] || [ "$MAX_FILES" -ge 1000 ] || [ "$MAX_FILES" -lt 1 ]; then
    echo "export-import-build error: --max-files must be an integer between 1 and 999 (got '$MAX_FILES')." >&2
    exit 2
fi

SOURCE_DIR="$(cd "$SOURCE_DIR" && pwd)"
mkdir -p "$OUTPUT_DIR"
OUTPUT_DIR="$(cd "$OUTPUT_DIR" && pwd)"

if [ "$OUTPUT_DIR" = "$SOURCE_DIR" ] || [[ "$OUTPUT_DIR" == "$SOURCE_DIR"/* && "$OUTPUT_DIR" != "$SOURCE_DIR/build/"* ]]; then
    echo "export-import-build error: --output ('$OUTPUT_DIR') must be outside source tree or under build/." >&2
    exit 2
fi

# Clean destination directory before materializing.
find "$OUTPUT_DIR" -mindepth 1 -maxdepth 1 -exec rm -rf {} +

is_excluded() {
    local rel="$1"
    case "$rel" in
        app/src/test/*|app/src/androidTest/*|app/src/benchmarkTest/*)
            return 0
            ;;
        core/src/test/*|core/src/testFixtures/*|core/src/liveTest/*|core/src/benchmarkTest/*)
            return 0
            ;;
        mockgrid/*|test-vectors/*)
            return 0
            ;;
        public/*|.github/*|.githooks/*|scripts/*)
            return 0
            ;;
        tools/ci/*|tools/opensim/*|tools/j2k/*)
            return 0
            ;;
        *)
            return 1
            ;;
    esac
}

MANIFEST_TMP="$(mktemp)"
trap 'rm -f "$MANIFEST_TMP"' EXIT

copy_tracked_file() {
    local rel="$1"
    if is_excluded "$rel"; then
        return 0
    fi
    local src="$SOURCE_DIR/$rel"
    if [ ! -e "$src" ] && [ ! -L "$src" ]; then
        return 0
    fi
    local dst="$OUTPUT_DIR/$rel"
    mkdir -p "$(dirname "$dst")"
    cp -p "$src" "$dst"
    printf '%s\n' "$rel" >> "$MANIFEST_TMP"
}

if git -C "$SOURCE_DIR" rev-parse --is-inside-work-tree >/dev/null 2>&1; then
    while IFS= read -r -d '' rel; do
        copy_tracked_file "$rel"
    done < <(git -C "$SOURCE_DIR" ls-files -z)
else
    while IFS= read -r -d '' abs; do
        rel="${abs#"$SOURCE_DIR/"}"
        case "$rel" in
            .git/*|build/*|.gradle/*|*/build/*) continue ;;
        esac
        copy_tracked_file "$rel"
    done < <(find "$SOURCE_DIR" -type f -print0)
fi

TOTAL_FILES="$(wc -l < "$MANIFEST_TMP" | tr -d '[:space:]')"

echo "=== Linkpoint-Android Import Build Export ==="
echo "Source:     $SOURCE_DIR"
echo "Output:     $OUTPUT_DIR"
echo "File count: $TOTAL_FILES (limit: <= $MAX_FILES, strict < 1000)"
echo ""
echo "Directory breakdown:"
awk -F/ '{
    if (NF == 1) print "(root)";
    else if ($1 == "app" || $1 == "core") {
        if (NF >= 3 && $2 == "src") print $1"/"$2"/"$3;
        else print $1;
    } else print $1;
}' "$MANIFEST_TMP" | sort | uniq -c | sort -rn

# Verify essential build files were exported.
REQUIRED_BUILD_FILES=(
    "settings.gradle.kts"
    "build.gradle.kts"
    "gradle.properties"
    "gradle/libs.versions.toml"
    "gradlew"
    "core/build.gradle.kts"
    "app/build.gradle.kts"
)
missing=0
for req in "${REQUIRED_BUILD_FILES[@]}"; do
    if [ ! -f "$OUTPUT_DIR/$req" ]; then
        echo "export-import-build error: required build file missing from export: $req" >&2
        missing=$((missing + 1))
    fi
done
if [ "$missing" -gt 0 ]; then
    exit 1
fi

if [ "$TOTAL_FILES" -ge 1000 ] || [ "$TOTAL_FILES" -gt "$MAX_FILES" ]; then
    echo "" >&2
    echo "export-import-build error: exported file count ($TOTAL_FILES) exceeds limit (max $MAX_FILES, strict < 1000)." >&2
    exit 1
fi

echo ""
echo "[export-import-build] OK: $TOTAL_FILES files exported (< 1,000 limit satisfied)."
