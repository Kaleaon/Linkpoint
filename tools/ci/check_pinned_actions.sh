#!/usr/bin/env bash
# Enforces that every external GitHub Actions `uses:` reference in workflow
# and composite action files is pinned to a full 40-character hexadecimal commit SHA.

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"

declare -a WORKFLOW_FILES=()
if [ "$#" -gt 0 ]; then
    WORKFLOW_FILES=("$@")
else
    shopt -s nullglob
    WORKFLOW_FILES=(
        "$REPO_ROOT/.github/workflows"/*.yml
        "$REPO_ROOT/.github/workflows"/*.yaml
        "$REPO_ROOT/.github/actions"/*/action.yml
        "$REPO_ROOT/.github/actions"/*/action.yaml
    )
    shopt -u nullglob
fi

if [ "${#WORKFLOW_FILES[@]}" -eq 0 ]; then
    echo "check_pinned_actions error: no workflow or action files found in .github/workflows/ or .github/actions/." >&2
    exit 1
fi

violations=0
checked_uses=0

for workflow_file in "${WORKFLOW_FILES[@]}"; do
    if [ ! -f "$workflow_file" ]; then
        echo "check_pinned_actions error: workflow file not found: $workflow_file" >&2
        exit 1
    fi

    display_path="${workflow_file#"$REPO_ROOT/"}"
    line_num=0

    while IFS= read -r line || [ -n "$line" ]; do
        line_num=$((line_num + 1))

        # Match YAML `uses:` lines (either `- uses: ...` or `  uses: ...`), ignoring comments.
        if [[ "$line" =~ ^[[:space:]]*(-[[:space:]]*)?uses:[[:space:]]*(.+)$ ]]; then
            raw_ref="${BASH_REMATCH[2]}"
            # Strip trailing inline YAML comment and surrounding whitespace.
            ref="${raw_ref%%[[:space:]]#*}"
            ref="${ref#"${ref%%[![:space:]]*}"}"
            ref="${ref%"${ref##*[![:space:]]}"}"
            # Strip matching single or double quotes if present.
            if [[ "$ref" == \"*\" && "$ref" == *\" ]]; then
                ref="${ref#\"}"
                ref="${ref%\"}"
            elif [[ "$ref" == \'*\' && "$ref" == *\' ]]; then
                ref="${ref#\'}"
                ref="${ref%\'}"
            fi

            # Local composite actions and local reusable workflows are exempt.
            if [[ "$ref" == ./* ]]; then
                continue
            fi

            checked_uses=$((checked_uses + 1))

            if [[ ! "$ref" =~ ^[^[:space:]@]+@[0-9a-f]{40}$ ]]; then
                echo "check_pinned_actions error: ${display_path}:${line_num}: unpinned action reference '${ref}'" >&2
                violations=$((violations + 1))
            fi
        fi
    done < "$workflow_file"
done

if [ "$violations" -gt 0 ]; then
    cat >&2 <<'EOF'

Every external GitHub Actions `uses:` reference must pin a full 40-character
lowercase hexadecimal commit SHA with a trailing version comment, for example:
  uses: actions/checkout@fbc6f3992d24b796d5a048ff273f7fcc4a7b6c09 # v5.1.0

Mutable tags (such as @v5 or @main) and short SHAs are rejected by CI and
.githooks/pre-commit.
EOF
    exit 1
fi

echo "[check_pinned_actions] OK: all ${checked_uses} external action reference(s) across ${#WORKFLOW_FILES[@]} workflow/action file(s) are pinned to 40-character commit SHAs."
