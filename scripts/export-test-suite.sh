#!/usr/bin/env bash
# Materializes the separated Linkpoint-Android test suite (unit tests,
# instrumentation tests, testFixtures, liveTest, benchmarkTest, mockgrid,
# protocol test vectors, and OpenSim/J2K test harnesses) for the `tests-only`
# branch or an optional external test repository.
#
# Usage:
#   ./scripts/export-test-suite.sh --output <dir> [--source <dir>] [--source-ref <sha>]

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DEFAULT_SOURCE="$(cd "$SCRIPT_DIR/.." && pwd)"

SOURCE_DIR="$DEFAULT_SOURCE"
OUTPUT_DIR=""
SOURCE_REF=""

usage() {
    cat <<'EOF'
Usage: export-test-suite.sh --output <dir> [--source <dir>] [--source-ref <sha>]

Exports all Linkpoint-Android test suites, testFixtures, liveTest,
benchmarkTest, mockgrid, protocol test vectors, and test harnesses into a
standalone directory with overlay instructions.

Options:
  --output <dir>      Destination directory for the exported test tree (required).
                      Existing contents are replaced cleanly.
  --source <dir>      Source repository directory (default: repo root).
  --source-ref <sha>  Source commit SHA/ref recorded in generated README.md
                      (default: git rev-parse HEAD if available).
  -h, --help          Show this help message.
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
        --source-ref)
            SOURCE_REF="${2:-}"
            shift 2
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        *)
            echo "export-test-suite error: unknown argument '$1'" >&2
            usage >&2
            exit 2
            ;;
    esac
done

if [ -z "$OUTPUT_DIR" ]; then
    echo "export-test-suite error: --output <dir> is required." >&2
    usage >&2
    exit 2
fi

SOURCE_DIR="$(cd "$SOURCE_DIR" && pwd)"
mkdir -p "$OUTPUT_DIR"
OUTPUT_DIR="$(cd "$OUTPUT_DIR" && pwd)"

if [ "$OUTPUT_DIR" = "$SOURCE_DIR" ] || [[ "$OUTPUT_DIR" == "$SOURCE_DIR"/* && "$OUTPUT_DIR" != "$SOURCE_DIR/build/"* ]]; then
    echo "export-test-suite error: --output ('$OUTPUT_DIR') must be outside source tree or under build/." >&2
    exit 2
fi

if [ -z "$SOURCE_REF" ]; then
    if git -C "$SOURCE_DIR" rev-parse --verify HEAD >/dev/null 2>&1; then
        SOURCE_REF="$(git -C "$SOURCE_DIR" rev-parse HEAD)"
    else
        SOURCE_REF="unknown"
    fi
fi

# Clean destination directory before materializing.
find "$OUTPUT_DIR" -mindepth 1 -maxdepth 1 -exec rm -rf {} +

is_included() {
    local rel="$1"
    case "$rel" in
        app/src/test/*|app/src/androidTest/*|app/src/benchmarkTest/*|\
        core/src/test/*|core/src/testFixtures/*|core/src/liveTest/*|core/src/benchmarkTest/*|\
        mockgrid/*|test-vectors/*|\
        tools/opensim/*|tools/j2k/*)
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
    if ! is_included "$rel"; then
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

cat > "$OUTPUT_DIR/README.md" <<EOF
# Linkpoint-Android Separated Test Suite (\`tests-only\`)

This tree is automatically exported from \`Kaleaon/Linkpoint-Android\` (\`main\` @ \`${SOURCE_REF}\`) by \`scripts/export-test-suite.sh\`.

It contains the test suites and test tooling excluded from the slim \`import-build\` branch:

- \`app/src/test/\`, \`app/src/androidTest/\`, \`app/src/benchmarkTest/\`
- \`core/src/test/\`, \`core/src/testFixtures/\`, \`core/src/liveTest/\`, \`core/src/benchmarkTest/\`
- \`mockgrid/\`
- \`test-vectors/\`
- \`tools/opensim/\`, \`tools/j2k/\`

## Running tests

1. **Standard CI / full checkout (recommended):**
   \`main\` in \`Kaleaon/Linkpoint-Android\` continues to contain both production sources and all test suites and runs the full CI verification pipeline on every PR and push.
2. **Overlaying \`tests-only\` onto \`import-build\`:**
   Copy the directories from this tree over an \`import-build\` checkout (keeping \`import-build\`'s root \`README.md\` if desired), then run Gradle as usual:

   \`\`\`sh
   rsync -a --exclude='.git' --exclude='README.md' /path/to/tests-only/ /path/to/import-build/
   cd /path/to/import-build
   ./gradlew :core:test :mockgrid:test -Plinkpoint.jvmOnly=true --dependency-verification=strict
   ./gradlew :app:testNativeTexcomp :app:testNativeJ2k :app:testDebugUnitTest --dependency-verification=strict
   \`\`\`
EOF

printf 'README.md\n' >> "$MANIFEST_TMP"

TOTAL_FILES="$(wc -l < "$MANIFEST_TMP" | tr -d '[:space:]')"

echo "=== Linkpoint-Android Test Suite Export ==="
echo "Source:     $SOURCE_DIR ($SOURCE_REF)"
echo "Output:     $OUTPUT_DIR"
echo "File count: $TOTAL_FILES"
echo ""
echo "Directory breakdown:"
awk -F/ '{
    if (NF == 1) print "(root)";
    else if ($1 == "app" || $1 == "core") {
        if (NF >= 3 && $2 == "src") print $1"/"$2"/"$3;
        else print $1;
    } else print $1;
}' "$MANIFEST_TMP" | sort | uniq -c | sort -rn

if [ "$TOTAL_FILES" -le 1 ]; then
    echo "export-test-suite error: no test files were exported from '$SOURCE_DIR'." >&2
    exit 1
fi

echo ""
echo "[export-test-suite] OK: $TOTAL_FILES files exported."
