#!/usr/bin/env bash
# Idempotently prunes already-merged remote branches under a given prefix
# (default: origin/stitch/*) while strictly protecting main, master,
# stitch/pr-assets, import-build, and tests-only. Also supports opt-in stale unmerged PR-less branch pruning
# via --prune-stale-without-pr --min-commits-behind 500.
#
# Delegates to tools/ci/prune_merged_branches.py.
#
# Usage:
#   ./tools/ci/prune_merged_branches.sh [--remote origin] [--base main] [--prefix stitch/] [--fetch] [--dry-run]
#   ./tools/ci/prune_merged_branches.sh --prune-stale-without-pr [--min-commits-behind 500] [--dry-run]
#
# Examples:
#   ./tools/ci/prune_merged_branches.sh --dry-run
#   ./tools/ci/prune_merged_branches.sh --fetch --dry-run
#   ./tools/ci/prune_merged_branches.sh
#   ./tools/ci/prune_merged_branches.sh --prune-stale-without-pr --min-commits-behind 500 --dry-run

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
exec python3 "${SCRIPT_DIR}/prune_merged_branches.py" "$@"
