#!/usr/bin/env python3
"""CI guardrail enforcing static Kotlin production source invariants.

Runs fast static checks across app/src/main/kotlin/ that previously lived as
source-scraping unit tests under app/src/test/kotlin/:

  1. Raw androidx.compose.ui.window.Dialog imports and Dialog(...) calls under
     app/src/main/kotlin/app/linkpoint/viewer/ui/ outside
     components/ThemedDialog.kt and components/AccessibleControls.kt.
  2. Raw Material IconButton(...) and DropdownMenuItem(...) calls under
     app/src/main/kotlin/app/linkpoint/viewer/ui/ outside
     components/ThemedControls.kt.
  3. Nested performUiAudio(...) inside ThemedIconButton(...) without
     playInteractionSound = false under
     app/src/main/kotlin/app/linkpoint/viewer/ui/.
  4. Inverted fillMaxSize(...) or fillMaxWidth(...) before widthIn(max = ...)
     in Compose modifier chains under
     app/src/main/kotlin/app/linkpoint/viewer/ui/.
  5. References to Build.VERSION_CODES.O, O_MR1, P, or Q under
     app/src/main/kotlin/ (enforcing the Android 10 / minSdk >= 29 baseline).
  6. Direct localized enum .label/.shortLabel reads and hardcoded
     "${routine.name} Copy" suffixes under
     app/src/main/kotlin/app/linkpoint/viewer/ui/.
  7. Hardcoded fixed-dp RoundedCornerShape(<n>.dp) literals in UI screen files
     under app/src/main/kotlin/app/linkpoint/viewer/ui/ (excluding components/
     wrappers and SettingsThemeStyle.kt NavChrome preview branches).
  8. DialogProperties(...) calls under app/src/main/kotlin/ missing
     decorFitsSystemWindows = false (enforcing Android 15-17 edge-to-edge modals).
  9. Scaffold(...) calls under app/src/main/kotlin/ missing an explicit
     contentWindowInsets argument (preventing default systemBars-only insets
     from clipping display cutouts and desktop caption bars).
"""

from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

MAIN_KOTLIN_REL_PATH = Path("app/src/main/kotlin")
UI_KOTLIN_REL_PATH = Path("app/src/main/kotlin/app/linkpoint/viewer/ui")

ALLOWED_RAW_DIALOG_FILES = frozenset(
    {
        "components/ThemedDialog.kt",
        "components/AccessibleControls.kt",
    }
)
ALLOWED_RAW_CONTROLS_FILES = frozenset(
    {
        "components/ThemedControls.kt",
    }
)

_KOTLIN_TOKEN_RE = re.compile(
    r'"""[\s\S]*?"""'
    r'|"(?:\\.|[^"\\])*"'
    r"|'(?:\\.|[^'\\])*'"
    r"|//[^\n]*"
    r"|/\*[\s\S]*?\*/"
)

_RAW_DIALOG_IMPORT_RE = re.compile(r"^\s*import\s+androidx\.compose\.ui\.window\.Dialog\b")
_RAW_DIALOG_CALL_RE = re.compile(r"\bDialog\s*\(")

_RAW_ICON_BUTTON_CALL_RE = re.compile(r"(?<![A-Za-z0-9_])IconButton\s*\(")
_RAW_DROPDOWN_CALL_RE = re.compile(r"(?<![A-Za-z0-9_])DropdownMenuItem\s*\(")

_THEMED_ICON_BUTTON_CALL_RE = re.compile(r"\bThemedIconButton\s*\(")
_FUN_DECL_RE = re.compile(r"\bfun\s+$")
_PERFORM_UI_AUDIO_RE = re.compile(r"\bperformUiAudio\s*\(")
_OPT_OUT_RE = re.compile(r"\bplayInteractionSound\s*=\s*false\b")

_FILL_START_RE = re.compile(r"\b(?:fillMaxSize|fillMaxWidth)\s*\(")
_WIDTH_IN_CALL_RE = re.compile(r"\bwidthIn\s*\(")
_MAX_ARG_RE = re.compile(r"\bmax\s*=")

_FORBIDDEN_ANDROID10_VERSION_CODES_RE = re.compile(
    r"\bBuild\.VERSION_CODES\.(?:O(?:_MR1)?|P|Q)\b"
)

_LOCALIZED_ENUM_NAMES = (
    "AbuseReportCategory",
    "AoSlot",
    "AssetBlacklistType",
    "BugReportSeverity",
    "BugReportStatus",
    "CacheBucket",
    "CameraMode",
    "CameraSnapPreset",
    "GridSearchLandType",
    "GridSearchPlaceCategory",
    "GridSearchSortOrder",
    "GridSearchTab",
    "MaturityRating",
    "McpAccessScope",
    "McpAuditDecision",
    "McpPermissionProfile",
    "McpToolCategory",
    "McpToolPermission",
    "MeshAnomalyType",
    "MeshAssetSourceKind",
    "MuteType",
    "PhotoLookFilter",
    "PoseBoneGroup",
    "PresenceStatus",
    "PrimPreset",
    "StudioBackdropMode",
    "StudioLightPlacement",
    "TerraformAction",
    "ToneMapperCurve",
    "WearableCategory",
    "WearableType",
    "WeatherPreset",
    "MovementControlStyle",
    "JoystickHorizontalMode",
    "ThumbstickPlacement",
    "DoubleTapLandAction",
    "ActionCategory",
    "WorldAction",
    "LeftStickMode",
    "GamepadPreset",
    "CornerProfile",
    "DensityProfile",
    "MotionProfile",
    "ShadowPolicy",
    "PaletteFamily",
    "AreaSearchBulkAction",
    "LayerManagerCategory",
    "BuildStudioTab",
    "LegacyMappingOption",
    "LegacyShininessOption",
    "LegacyBumpinessOption",
    "GridSplashTab",
    "InventoryViewMode",
    "RecentTimeWindow",
    "InventoryAssetFilter",
    "NotificationFilterTab",
    "PhototoolsTab",
    "ClassifiedCategory",
    "LocalChatRange",
    "TouchCockpitTab",
    "UiAudioProfile",
    "VSyncMode",
    "FrameRateCap",
    "GraphicsPreset",
    "SnapshotFormat",
    "SnapshotResolution",
    "SnapshotFramingMode",
    "VideoResolution",
    "FilamentBackendApi",
    "AntiAliasingMode",
    "SsaoQuality",
)

_DIRECT_ENUM_LABEL_RE = re.compile(
    r"\b(?:" + "|".join(_LOCALIZED_ENUM_NAMES) + r")\.[A-Z0-9_]+\.(?:label|shortLabel)\b"
)
_RAW_ROUTINE_COPY_RE = re.compile(r"\$\{routine\.name\}\s+Copy")

_FIXED_DP_ROUNDED_CORNER_SHAPE_RE = re.compile(
    r"(?<![A-Za-z0-9_.])RoundedCornerShape\s*\([^)]*\b\d+(?:\.\d+)?\.dp\b[^)]*\)"
)

_DECL_PREFIX_RE = re.compile(r"\b(?:fun|class)\s+$")
_DIALOG_PROPERTIES_CALL_RE = re.compile(r"(?<![A-Za-z0-9_])DialogProperties\s*\(")
_DECOR_FITS_SYSTEM_WINDOWS_FALSE_RE = re.compile(r"\bdecorFitsSystemWindows\s*=\s*false\b")

_SCAFFOLD_CALL_RE = re.compile(r"(?<![A-Za-z0-9_])Scaffold\s*\(")
_CONTENT_WINDOW_INSETS_ARG_RE = re.compile(r"\bcontentWindowInsets\s*=")

def mask_kotlin_strings_and_comments(source: str) -> str:
    """Replace comments and string/char literals with spaces while preserving line numbers and indices."""

    def _replace(match: re.Match[str]) -> str:
        token = match.group(0)
        return "".join("\n" if ch == "\n" else " " for ch in token)

    return _KOTLIN_TOKEN_RE.sub(_replace, source)


def _skip_balanced_parens(masked: str, open_idx: int) -> int:
    """Return index immediately after the matching ')' for masked[open_idx] == '(', or -1."""
    depth = 0
    i = open_idx
    n = len(masked)
    while i < n:
        ch = masked[i]
        if ch == "(":
            depth += 1
        elif ch == ")":
            depth -= 1
            if depth == 0:
                return i + 1
        i += 1
    return -1


def find_raw_compose_dialog_violations(source: str, rel_path: str) -> list[str]:
    """Find raw androidx.compose.ui.window.Dialog imports or Dialog(...) calls in a UI file."""
    if rel_path in ALLOWED_RAW_DIALOG_FILES:
        return []
    masked = mask_kotlin_strings_and_comments(source)
    raw_lines = source.splitlines()
    masked_lines = masked.splitlines()
    violations: list[str] = []
    for idx, masked_line in enumerate(masked_lines):
        if _RAW_DIALOG_IMPORT_RE.search(masked_line) or _RAW_DIALOG_CALL_RE.search(masked_line):
            trimmed = raw_lines[idx].strip() if idx < len(raw_lines) else masked_line.strip()
            violations.append(
                f"{UI_KOTLIN_REL_PATH.as_posix()}/{rel_path}:{idx + 1}: "
                f"raw Compose Dialog must route through ThemedModalDialog: {trimmed}"
            )
    return violations


def find_raw_icon_button_or_dropdown_violations(source: str, rel_path: str) -> list[str]:
    """Find raw Material IconButton(...) or DropdownMenuItem(...) calls in a UI file."""
    if rel_path in ALLOWED_RAW_CONTROLS_FILES:
        return []
    masked = mask_kotlin_strings_and_comments(source)
    raw_lines = source.splitlines()
    masked_lines = masked.splitlines()
    violations: list[str] = []
    for idx, masked_line in enumerate(masked_lines):
        if _RAW_ICON_BUTTON_CALL_RE.search(masked_line) or _RAW_DROPDOWN_CALL_RE.search(
            masked_line
        ):
            trimmed = raw_lines[idx].strip() if idx < len(raw_lines) else masked_line.strip()
            violations.append(
                f"{UI_KOTLIN_REL_PATH.as_posix()}/{rel_path}:{idx + 1}: "
                f"raw IconButton/DropdownMenuItem must route through ThemedIconButton/ThemedDropdownMenuItem: {trimmed}"
            )
    return violations


def find_nested_perform_ui_audio_violations(source: str, rel_path: str) -> list[str]:
    """Find ThemedIconButton(...) calls nesting performUiAudio(...) without playInteractionSound = false."""
    masked = mask_kotlin_strings_and_comments(source)
    violations: list[str] = []
    n = len(masked)
    search_from = 0

    while search_from < n:
        match = _THEMED_ICON_BUTTON_CALL_RE.search(masked, search_from)
        if match is None:
            break
        search_from = match.end()
        prefix_start = max(0, match.start() - 12)
        if _FUN_DECL_RE.search(masked[prefix_start : match.start()]) is not None:
            continue

        open_paren_idx = match.end() - 1
        call_end = _skip_balanced_parens(masked, open_paren_idx)
        if call_end < 0:
            call_end = n
        call_masked = masked[match.start() : call_end]
        if (
            _PERFORM_UI_AUDIO_RE.search(call_masked) is not None
            and _OPT_OUT_RE.search(call_masked) is None
        ):
            line = source.count("\n", 0, match.start()) + 1
            violations.append(
                f"{UI_KOTLIN_REL_PATH.as_posix()}/{rel_path}:{line}: "
                f"nests performUiAudio inside ThemedIconButton without playInteractionSound = false"
            )

    return violations


def _contains_width_in_max(masked_expr: str) -> bool:
    """Return True if masked_expr contains a widthIn(...) call with a max = ... argument."""
    for width_match in _WIDTH_IN_CALL_RE.finditer(masked_expr):
        open_paren = width_match.end() - 1
        call_end = _skip_balanced_parens(masked_expr, open_paren)
        args = (
            masked_expr[open_paren + 1 :]
            if call_end < 0
            else masked_expr[open_paren + 1 : call_end - 1]
        )
        if _MAX_ARG_RE.search(args) is not None:
            return True
    return False


def find_inverted_fill_max_before_width_in(source: str) -> list[tuple[int, str]]:
    """Find Compose modifier chains placing fillMaxSize()/fillMaxWidth() before widthIn(max = ...)."""
    masked = mask_kotlin_strings_and_comments(source)
    results: list[tuple[int, str]] = []
    n = len(masked)

    for match in _FILL_START_RE.finditer(masked):
        open_paren_idx = match.end() - 1
        pos = _skip_balanced_parens(masked, open_paren_idx)
        while 0 <= pos < n:
            while pos < n and masked[pos].isspace():
                pos += 1
            if pos >= n or masked[pos] != ".":
                break
            pos += 1
            while pos < n and masked[pos].isspace():
                pos += 1
            name_start = pos
            while pos < n and (masked[pos].isalnum() or masked[pos] == "_"):
                pos += 1
            call_name = masked[name_start:pos]
            if not call_name:
                break
            while pos < n and masked[pos].isspace():
                pos += 1
            if pos >= n or masked[pos] != "(":
                break
            call_end = _skip_balanced_parens(masked, pos)
            if call_end < 0:
                break
            if call_name == "widthIn":
                args = masked[pos + 1 : call_end - 1]
                if _MAX_ARG_RE.search(args) is not None:
                    line = source.count("\n", 0, match.start()) + 1
                    snippet = re.sub(r"\s+", " ", source[match.start() : call_end])
                    results.append((line, snippet))
                    break
            elif call_name == "then":
                args = masked[pos + 1 : call_end - 1]
                if _contains_width_in_max(args):
                    line = source.count("\n", 0, match.start()) + 1
                    snippet = re.sub(r"\s+", " ", source[match.start() : call_end])
                    results.append((line, snippet))
                    break
            pos = call_end

    return results


def find_android10_version_code_violations(source: str, repo_rel_path: str) -> list[str]:
    """Find Build.VERSION_CODES.{O,O_MR1,P,Q} references in production Kotlin source."""
    masked = mask_kotlin_strings_and_comments(source)
    violations: list[str] = []
    for idx, masked_line in enumerate(masked.splitlines()):
        match = _FORBIDDEN_ANDROID10_VERSION_CODES_RE.search(masked_line)
        if match is not None:
            violations.append(
                f"{repo_rel_path}:{idx + 1}: "
                f"production Kotlin code must not reference {match.group(0)} under Android 10 (minSdk >= 29)"
            )
    return violations


def mask_kotlin_comments(source: str) -> str:
    """Replace // and /* ... */ comments with spaces while preserving strings, line numbers, and indices."""

    def _replace(match: re.Match[str]) -> str:
        token = match.group(0)
        if token.startswith(('"', "'")):
            return token
        return "".join("\n" if ch == "\n" else " " for ch in token)

    return _KOTLIN_TOKEN_RE.sub(_replace, source)


def find_raw_enum_label_or_routine_copy_violations(source: str, rel_path: str) -> list[str]:
    """Find direct localized enum .label/.shortLabel reads or hardcoded routine Copy suffixes in viewer/ui."""
    masked = mask_kotlin_strings_and_comments(source)
    comments_masked = mask_kotlin_comments(source)
    violations: list[str] = []

    for match in _DIRECT_ENUM_LABEL_RE.finditer(masked):
        line = source.count("\n", 0, match.start()) + 1
        violations.append(
            f"{UI_KOTLIN_REL_PATH.as_posix()}/{rel_path}:{line}: "
            f"direct raw enum label '{match.group(0)}' must resolve via stringResource(...labelRes)"
        )

    for match in _RAW_ROUTINE_COPY_RE.finditer(comments_masked):
        line = source.count("\n", 0, match.start()) + 1
        violations.append(
            f"{UI_KOTLIN_REL_PATH.as_posix()}/{rel_path}:{line}: "
            f"hardcoded routine Copy suffix '{match.group(0)}' must use R.string.automation_routine_copy_name"
        )

    return violations


def find_fixed_dp_rounded_corner_shape_violations(source: str, rel_path: str) -> list[str]:
    """Find hardcoded fixed-dp RoundedCornerShape(<n>.dp) literals in UI screen files."""
    if rel_path.startswith("components/") or rel_path == "SettingsThemeStyle.kt":
        return []
    masked = mask_kotlin_strings_and_comments(source)
    violations: list[str] = []
    for match in _FIXED_DP_ROUNDED_CORNER_SHAPE_RE.finditer(masked):
        line = source.count("\n", 0, match.start()) + 1
        snippet = re.sub(r"\s+", " ", source[match.start() : match.end()])
        violations.append(
            f"{UI_KOTLIN_REL_PATH.as_posix()}/{rel_path}:{line}: "
            f"screen files must use look/layout shape tokens instead of hardcoded fixed-dp shape '{snippet}'"
        )
    return violations


def _strip_nested_groups(masked_args: str) -> str:
    """Replace characters inside nested (...), {...}, or [...] groups with spaces."""
    out: list[str] = []
    depth = 0
    for ch in masked_args:
        if ch in "({[":
            depth += 1
            out.append(" ")
        elif ch in ")}]":
            depth = max(0, depth - 1)
            out.append(" ")
        elif depth == 0:
            out.append(ch)
        else:
            out.append("\n" if ch == "\n" else " ")
    return "".join(out)


def find_dialog_properties_insets_violations(source: str, repo_rel_path: str) -> list[str]:
    """Find DialogProperties(...) calls missing decorFitsSystemWindows = false."""
    masked = mask_kotlin_strings_and_comments(source)
    violations: list[str] = []
    n = len(masked)
    search_from = 0

    while search_from < n:
        match = _DIALOG_PROPERTIES_CALL_RE.search(masked, search_from)
        if match is None:
            break
        search_from = match.end()
        prefix_start = max(0, match.start() - 12)
        if _DECL_PREFIX_RE.search(masked[prefix_start : match.start()]) is not None:
            continue

        open_paren_idx = match.end() - 1
        call_end = _skip_balanced_parens(masked, open_paren_idx)
        args = masked[open_paren_idx + 1 : call_end - 1] if call_end > open_paren_idx else masked[open_paren_idx + 1 :]
        top_level_args = _strip_nested_groups(args)
        if _DECOR_FITS_SYSTEM_WINDOWS_FALSE_RE.search(top_level_args) is None:
            line = source.count("\n", 0, match.start()) + 1
            violations.append(
                f"{repo_rel_path}:{line}: "
                f"DialogProperties(...) must explicitly set decorFitsSystemWindows = false"
            )

    return violations


def find_scaffold_insets_violations(source: str, repo_rel_path: str) -> list[str]:
    """Find Scaffold(...) calls missing an explicit contentWindowInsets argument."""
    masked = mask_kotlin_strings_and_comments(source)
    violations: list[str] = []
    n = len(masked)
    search_from = 0

    while search_from < n:
        match = _SCAFFOLD_CALL_RE.search(masked, search_from)
        if match is None:
            break
        search_from = match.end()
        prefix_start = max(0, match.start() - 12)
        if _DECL_PREFIX_RE.search(masked[prefix_start : match.start()]) is not None:
            continue

        open_paren_idx = match.end() - 1
        call_end = _skip_balanced_parens(masked, open_paren_idx)
        args = masked[open_paren_idx + 1 : call_end - 1] if call_end > open_paren_idx else masked[open_paren_idx + 1 :]
        top_level_args = _strip_nested_groups(args)
        if _CONTENT_WINDOW_INSETS_ARG_RE.search(top_level_args) is None:
            line = source.count("\n", 0, match.start()) + 1
            violations.append(
                f"{repo_rel_path}:{line}: "
                f"Scaffold(...) must explicitly set contentWindowInsets (e.g. safeAreaChromeInsets() or WindowInsets(0, 0, 0, 0))"
            )

    return violations


def check_repo(repo_root: Path) -> tuple[list[str], int, int]:
    """Run all nine static Kotlin source invariants.

    Returns (violations, ui_files_scanned, main_files_scanned).
    """
    violations: list[str] = []

    ui_dir = repo_root / UI_KOTLIN_REL_PATH
    if not ui_dir.is_dir():
        return [f"missing UI Kotlin directory '{UI_KOTLIN_REL_PATH.as_posix()}'"], 0, 0

    main_dir = repo_root / MAIN_KOTLIN_REL_PATH
    if not main_dir.is_dir():
        return [f"missing production Kotlin directory '{MAIN_KOTLIN_REL_PATH.as_posix()}'"], 0, 0

    ui_files = sorted(
        (p for p in ui_dir.rglob("*.kt") if p.is_file()),
        key=lambda p: p.relative_to(ui_dir).as_posix(),
    )
    for kt_file in ui_files:
        rel_ui = kt_file.relative_to(ui_dir).as_posix()
        source = kt_file.read_text(encoding="utf-8")
        violations.extend(find_raw_compose_dialog_violations(source, rel_ui))
        violations.extend(find_raw_icon_button_or_dropdown_violations(source, rel_ui))
        violations.extend(find_nested_perform_ui_audio_violations(source, rel_ui))
        violations.extend(find_raw_enum_label_or_routine_copy_violations(source, rel_ui))
        violations.extend(find_fixed_dp_rounded_corner_shape_violations(source, rel_ui))
        for line, snippet in find_inverted_fill_max_before_width_in(source):
            violations.append(
                f"{UI_KOTLIN_REL_PATH.as_posix()}/{rel_ui}:{line}: "
                f"inverted fillMaxSize()/fillMaxWidth() before widthIn(max = ...) "
                f"(place widthIn(max = ...) first or use ResponsiveScreenContainer): {snippet}"
            )

    main_files = sorted(
        (p for p in main_dir.rglob("*.kt") if p.is_file()),
        key=lambda p: p.relative_to(repo_root).as_posix(),
    )
    for kt_file in main_files:
        rel_repo = kt_file.relative_to(repo_root).as_posix()
        source = kt_file.read_text(encoding="utf-8")
        violations.extend(find_android10_version_code_violations(source, rel_repo))
        violations.extend(find_dialog_properties_insets_violations(source, rel_repo))
        violations.extend(find_scaffold_insets_violations(source, rel_repo))

    return violations, len(ui_files), len(main_files)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Enforce static Kotlin production source invariants."
    )
    parser.add_argument(
        "--repo-root",
        type=Path,
        default=Path(__file__).resolve().parents[2],
        help="Repository root directory.",
    )
    args = parser.parse_args(argv)
    repo_root = args.repo_root.resolve()

    violations, ui_count, main_count = check_repo(repo_root)
    if violations:
        for err in violations:
            sys.stderr.write(f"check_kotlin_source_invariants error: {err}\n")
        return 1

    print(
        f"[check_kotlin_source_invariants] OK: all 9 static Kotlin source invariants passed "
        f"({ui_count} UI file(s), {main_count} production file(s) scanned)."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
