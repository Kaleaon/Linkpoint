"""Unit tests for tools/ci/check_kotlin_source_invariants.py."""

from __future__ import annotations

import sys
import tempfile
import unittest
from pathlib import Path

_TOOLS_CI_DIR = str(Path(__file__).resolve().parent)
if _TOOLS_CI_DIR not in sys.path:
    sys.path.insert(0, _TOOLS_CI_DIR)

from check_kotlin_source_invariants import (
    MAIN_KOTLIN_REL_PATH,
    UI_KOTLIN_REL_PATH,
    check_repo,
    find_android10_version_code_violations,
    find_dialog_properties_insets_violations,
    find_fixed_dp_rounded_corner_shape_violations,
    find_inverted_fill_max_before_width_in,
    find_nested_perform_ui_audio_violations,
    find_raw_compose_dialog_violations,
    find_raw_enum_label_or_routine_copy_violations,
    find_raw_icon_button_or_dropdown_violations,
    find_scaffold_insets_violations,
)


class CheckKotlinSourceInvariantsTest(unittest.TestCase):
    # --- Invariant 1: Raw Compose Dialog ---

    def test_raw_compose_dialog_rejects_import_and_call_outside_wrappers(self) -> None:
        source = (
            "package app.linkpoint.viewer.ui\n"
            "import androidx.compose.ui.window.Dialog\n"
            "fun Sample() {\n"
            "    Dialog(onDismissRequest = {}) {}\n"
            "}\n"
        )
        violations = find_raw_compose_dialog_violations(source, "SampleScreen.kt")
        self.assertEqual(len(violations), 2)
        self.assertIn("SampleScreen.kt:2:", violations[0])
        self.assertIn("SampleScreen.kt:4:", violations[1])

    def test_raw_compose_dialog_allows_shared_modal_wrappers_and_ignores_comments_and_strings(self) -> None:
        raw_source = (
            "import androidx.compose.ui.window.Dialog\n"
            "fun Wrapper() { Dialog(onDismissRequest = {}) {} }\n"
        )
        self.assertEqual(
            find_raw_compose_dialog_violations(raw_source, "components/ThemedDialog.kt"),
            [],
        )
        self.assertEqual(
            find_raw_compose_dialog_violations(raw_source, "components/AccessibleControls.kt"),
            [],
        )

        commented_and_themed = (
            "// import androidx.compose.ui.window.Dialog\n"
            "/* Dialog(onDismissRequest = {}) */\n"
            'val note = "Dialog(onDismissRequest = {})"\n'
            "fun Safe() {\n"
            "    ThemedModalDialog(onDismissRequest = {}) {}\n"
            "}\n"
        )
        self.assertEqual(
            find_raw_compose_dialog_violations(commented_and_themed, "SafeScreen.kt"),
            [],
        )

    # --- Invariant 2: Raw IconButton and DropdownMenuItem ---

    def test_raw_icon_button_and_dropdown_menu_item_rejects_outside_themed_controls(self) -> None:
        source = (
            "fun Sample() {\n"
            "    IconButton(onClick = {}) {}\n"
            "    DropdownMenuItem(text = {}, onClick = {})\n"
            "}\n"
        )
        violations = find_raw_icon_button_or_dropdown_violations(source, "SampleScreen.kt")
        self.assertEqual(len(violations), 2)
        self.assertIn("SampleScreen.kt:2:", violations[0])
        self.assertIn("SampleScreen.kt:3:", violations[1])

    def test_raw_icon_button_and_dropdown_allows_themed_controls_and_prefixed_wrappers(self) -> None:
        raw_source = (
            "fun Wrapper() {\n"
            "    IconButton(onClick = {}) {}\n"
            "    DropdownMenuItem(text = {}, onClick = {})\n"
            "}\n"
        )
        self.assertEqual(
            find_raw_icon_button_or_dropdown_violations(raw_source, "components/ThemedControls.kt"),
            [],
        )

        safe_source = (
            "// IconButton(onClick = {}) {}\n"
            "/* DropdownMenuItem(text = {}, onClick = {}) */\n"
            'val label = "IconButton() DropdownMenuItem()"\n'
            "fun Safe() {\n"
            "    ThemedIconButton(onClick = {}) {}\n"
            "    ThemedDropdownMenuItem(text = {}, onClick = {})\n"
            "}\n"
        )
        self.assertEqual(
            find_raw_icon_button_or_dropdown_violations(safe_source, "SafeScreen.kt"),
            [],
        )

    # --- Invariant 3: Nested performUiAudio inside ThemedIconButton ---

    def test_nested_perform_ui_audio_rejects_missing_opt_out_and_handles_parens_in_strings(self) -> None:
        source = (
            "fun Toolbar() {\n"
            "    ThemedIconButton(\n"
            '        contentDescription = "Close ) button",\n'
            "        onClick = {\n"
            "            performUiAudio(UiInteractionSound.TOGGLE_ON)\n"
            "        },\n"
            "    ) {}\n"
            "}\n"
        )
        violations = find_nested_perform_ui_audio_violations(source, "Toolbar.kt")
        self.assertEqual(len(violations), 1)
        self.assertIn("Toolbar.kt:2:", violations[0])

    def test_nested_perform_ui_audio_allows_opt_out_fun_decl_and_commented_calls(self) -> None:
        source = (
            "fun ThemedIconButton(\n"
            "    onClick: () -> Unit,\n"
            ") {\n"
            "    performUiAudio(UiInteractionSound.BUTTON_TAP)\n"
            "}\n"
            "\n"
            "fun Toolbar() {\n"
            "    ThemedIconButton(\n"
            "        playInteractionSound = false,\n"
            "        onClick = { performUiAudio(UiInteractionSound.TOGGLE_ON) },\n"
            "    ) {}\n"
            "    ThemedIconButton(\n"
            "        // performUiAudio(UiInteractionSound.TOGGLE_ON)\n"
            '        contentDescription = "performUiAudio(x)",\n'
            "        onClick = { doWork() },\n"
            "    ) {}\n"
            "}\n"
        )
        self.assertEqual(
            find_nested_perform_ui_audio_violations(source, "Toolbar.kt"),
            [],
        )

    # --- Invariant 4: Inverted fillMaxSize / fillMaxWidth before widthIn(max = ...) ---

    def test_inverted_fill_max_before_width_in_catches_direct_intermediate_and_fill_max_size(self) -> None:
        direct_inverted = (
            "Modifier\n"
            "    .fillMaxWidth()\n"
            "    .widthIn(max = 460.dp)\n"
        )
        self.assertEqual(len(find_inverted_fill_max_before_width_in(direct_inverted)), 1)

        intermediate_inverted = (
            "Modifier\n"
            "    .fillMaxWidth()\n"
            "    .safeTopBarPadding()\n"
            "    .padding(horizontal = 16.dp, vertical = 12.dp)\n"
            "    // cap width on tablets\n"
            "    .widthIn(max = 460.dp)\n"
            '    .testTag("alert_toast_host")\n'
        )
        self.assertEqual(len(find_inverted_fill_max_before_width_in(intermediate_inverted)), 1)

        fill_max_size_inverted = (
            "Modifier\n"
            "    .fillMaxSize()\n"
            '    .testTag("contains ) paren")\n'
            "    .padding(8.dp)\n"
            "    .widthIn(min = 120.dp, max = 520.dp)\n"
        )
        self.assertEqual(len(find_inverted_fill_max_before_width_in(fill_max_size_inverted)), 1)

    def test_inverted_fill_max_before_width_in_allows_valid_order_min_only_and_comments(self) -> None:
        valid_order = (
            "Modifier\n"
            "    .safeTopBarPadding()\n"
            "    .widthIn(max = 460.dp)\n"
            "    .fillMaxWidth()\n"
            "    .padding(horizontal = 16.dp, vertical = 12.dp)\n"
        )
        self.assertEqual(find_inverted_fill_max_before_width_in(valid_order), [])

        min_only = (
            "Modifier\n"
            "    .fillMaxWidth()\n"
            "    .widthIn(min = 120.dp)\n"
        )
        self.assertEqual(find_inverted_fill_max_before_width_in(min_only), [])

        commented_and_string = (
            "// Modifier.fillMaxWidth().widthIn(max = 460.dp)\n"
            'val example = "Modifier.fillMaxSize().widthIn(max = 520.dp)"\n'
        )
        self.assertEqual(find_inverted_fill_max_before_width_in(commented_and_string), [])

    def test_inverted_fill_max_before_width_in_inspects_then_chains(self) -> None:
        inverted_then = (
            "Modifier\n"
            "    .align(Alignment.CenterEnd)\n"
            "    .fillMaxHeight()\n"
            "    .fillMaxWidth(effectiveWidthFraction)\n"
            "    .then(if (isFullWidth) Modifier else Modifier.widthIn(max = 420.dp))\n"
        )
        violations = find_inverted_fill_max_before_width_in(inverted_then)
        self.assertEqual(len(violations), 1)
        self.assertEqual(violations[0][0], 4)

        nested_parens_then = (
            "Modifier\n"
            "    .fillMaxWidth(if (compact) 0.9f else 0.8f)\n"
            "    .padding(horizontal = 8.dp)\n"
            "    .then(if (capEnabled && (width > 600.dp)) Modifier.widthIn(min = 280.dp, max = 420.dp) else Modifier)\n"
        )
        self.assertEqual(len(find_inverted_fill_max_before_width_in(nested_parens_then)), 1)

        valid_reversed_then = (
            "Modifier\n"
            "    .align(Alignment.CenterEnd)\n"
            "    .fillMaxHeight()\n"
            "    .then(if (isFullWidth) Modifier else Modifier.widthIn(max = 420.dp))\n"
            "    .fillMaxWidth(effectiveWidthFraction)\n"
        )
        self.assertEqual(find_inverted_fill_max_before_width_in(valid_reversed_then), [])

        min_only_and_masked_then = (
            "Modifier\n"
            "    .fillMaxWidth()\n"
            "    .then(if (minCap) Modifier.widthIn(min = 240.dp) else Modifier)\n"
            "    .then(\n"
            "        // Modifier.widthIn(max = 420.dp)\n"
            '        Modifier.testTag("widthIn(max = 420.dp)")\n'
            "    )\n"
        )
        self.assertEqual(find_inverted_fill_max_before_width_in(min_only_and_masked_then), [])

    # --- Invariant 5: Android 10 baseline Build.VERSION_CODES ---

    def test_android10_version_codes_rejects_o_omr1_p_q_and_allows_r_plus_and_comments(self) -> None:
        bad_source = (
            "val a = Build.VERSION_CODES.O\n"
            "val b = Build.VERSION_CODES.O_MR1\n"
            "val c = Build.VERSION_CODES.P\n"
            "val d = Build.VERSION_CODES.Q\n"
        )
        violations = find_android10_version_code_violations(
            bad_source, "app/src/main/kotlin/app/linkpoint/viewer/Legacy.kt"
        )
        self.assertEqual(len(violations), 4)
        self.assertIn("Legacy.kt:1:", violations[0])
        self.assertIn("Legacy.kt:4:", violations[3])

        good_source = (
            "// Build.VERSION_CODES.O is below minSdk 29\n"
            "/* Build.VERSION_CODES.Q */\n"
            'val doc = "Build.VERSION_CODES.P"\n'
            "val r = Build.VERSION_CODES.R\n"
            "val s = Build.VERSION_CODES.S\n"
            "val t = Build.VERSION_CODES.TIRAMISU\n"
        )
        self.assertEqual(
            find_android10_version_code_violations(
                good_source, "app/src/main/kotlin/app/linkpoint/viewer/Modern.kt"
            ),
            [],
        )

    # --- Invariant 6: Direct localized enum .label/.shortLabel and routine Copy suffix ---

    def test_raw_enum_label_and_routine_copy_rejects_unlocalized_usage_and_allows_string_res(self) -> None:
        bad_source = (
            "fun Sample(routine: QuickRoutine) {\n"
            "    Text(CameraMode.ORBIT.label)\n"
            "    Text(VideoResolution.HD_720P.shortLabel)\n"
            '    val copyName = "${routine.name} Copy"\n'
            "}\n"
        )
        violations = find_raw_enum_label_or_routine_copy_violations(bad_source, "SampleScreen.kt")
        self.assertEqual(len(violations), 3)
        self.assertIn("SampleScreen.kt:2:", violations[0])
        self.assertIn("SampleScreen.kt:3:", violations[1])
        self.assertIn("SampleScreen.kt:4:", violations[2])

        good_source = (
            "// CameraMode.ORBIT.label\n"
            '/* "${routine.name} Copy" */\n'
            "fun Safe(routine: QuickRoutine) {\n"
            "    Text(stringResource(CameraMode.ORBIT.labelRes()))\n"
            "    Text(stringResource(VideoResolution.HD_720P.labelRes))\n"
            "    val copyName = context.getString(R.string.automation_routine_copy_name, routine.name)\n"
            "}\n"
        )
        self.assertEqual(
            find_raw_enum_label_or_routine_copy_violations(good_source, "SafeScreen.kt"),
            [],
        )

    # --- Invariant 7: Fixed-dp RoundedCornerShape literals in UI screen files ---

    def test_fixed_dp_rounded_corner_shape_rejects_literals_in_screens(self) -> None:
        bad_source = (
            "val a = RoundedCornerShape(12.dp)\n"
            "val b = RoundedCornerShape(topStart = 8.dp, bottomEnd = 4.5.dp)\n"
        )
        violations = find_fixed_dp_rounded_corner_shape_violations(
            bad_source, "QuickPrefsDrawer.kt"
        )
        self.assertEqual(len(violations), 2)
        self.assertIn("QuickPrefsDrawer.kt:1:", violations[0])
        self.assertIn("QuickPrefsDrawer.kt:2:", violations[1])

    def test_fixed_dp_rounded_corner_shape_allows_tokens_components_theme_style_and_comments(self) -> None:
        raw_fixed = "val a = RoundedCornerShape(12.dp)\n"
        self.assertEqual(
            find_fixed_dp_rounded_corner_shape_violations(raw_fixed, "components/ThemedControls.kt"),
            [],
        )
        self.assertEqual(
            find_fixed_dp_rounded_corner_shape_violations(raw_fixed, "SettingsThemeStyle.kt"),
            [],
        )

        token_and_comments = (
            "// RoundedCornerShape(12.dp)\n"
            "/* RoundedCornerShape(8.dp) */\n"
            'val doc = "RoundedCornerShape(12.dp)"\n'
            "val ok1 = RoundedCornerShape(layout.cornerMedium)\n"
            "val ok2 = look.tileShape\n"
        )
        self.assertEqual(
            find_fixed_dp_rounded_corner_shape_violations(token_and_comments, "QuickPrefsDrawer.kt"),
            [],
        )

    # --- Invariant 8: DialogProperties decorFitsSystemWindows = false ---

    def test_dialog_properties_insets_rejects_missing_or_true_decor_fits_including_multiline(self) -> None:
        bad_source = (
            "fun Modal() {\n"
            "    val a = DialogProperties()\n"
            "    val b = androidx.compose.ui.window.DialogProperties(\n"
            "        usePlatformDefaultWidth = false,\n"
            "        dismissOnBackPress = false,\n"
            "    )\n"
            "    val c = DialogProperties(\n"
            "        usePlatformDefaultWidth = false,\n"
            "        decorFitsSystemWindows = true,\n"
            "    )\n"
            "}\n"
        )
        violations = find_dialog_properties_insets_violations(
            bad_source, "app/src/main/kotlin/app/linkpoint/viewer/update/UpdateGate.kt"
        )
        self.assertEqual(len(violations), 3)
        self.assertIn("UpdateGate.kt:2:", violations[0])
        self.assertIn("UpdateGate.kt:3:", violations[1])
        self.assertIn("UpdateGate.kt:7:", violations[2])

    def test_dialog_properties_insets_allows_valid_calls_comments_strings_and_prefixed_names(self) -> None:
        good_source = (
            "// DialogProperties()\n"
            "/* DialogProperties(usePlatformDefaultWidth = false) */\n"
            'val doc = "DialogProperties(dismissOnBackPress = false)"\n'
            "fun Safe() {\n"
            "    val a = DialogProperties(decorFitsSystemWindows = false)\n"
            "    val b = androidx.compose.ui.window.DialogProperties(\n"
            "        usePlatformDefaultWidth = false,\n"
            "        decorFitsSystemWindows = false,\n"
            "    )\n"
            "    val c = CustomDialogProperties(usePlatformDefaultWidth = false)\n"
            "}\n"
        )
        self.assertEqual(
            find_dialog_properties_insets_violations(
                good_source, "app/src/main/kotlin/app/linkpoint/viewer/ui/SafeDialog.kt"
            ),
            [],
        )

    # --- Invariant 9: Scaffold explicit contentWindowInsets ---

    def test_scaffold_insets_rejects_missing_content_window_insets_including_multiline_and_nested(self) -> None:
        bad_source = (
            "fun Screen() {\n"
            "    Scaffold(\n"
            "        modifier = Modifier.fillMaxSize(),\n"
            "        containerColor = cs.surface,\n"
            "        topBar = {\n"
            "            InnerHelper(contentWindowInsets = safeAreaChromeInsets())\n"
            "        },\n"
            "    ) {}\n"
            "    androidx.compose.material3.Scaffold(containerColor = cs.surface) {}\n"
            "}\n"
        )
        violations = find_scaffold_insets_violations(
            bad_source, "app/src/main/kotlin/app/linkpoint/viewer/ui/BrokenScreen.kt"
        )
        self.assertEqual(len(violations), 2)
        self.assertIn("BrokenScreen.kt:2:", violations[0])
        self.assertIn("BrokenScreen.kt:9:", violations[1])

    def test_scaffold_insets_allows_explicit_insets_comments_strings_and_prefixed_wrappers(self) -> None:
        good_source = (
            "// Scaffold(containerColor = cs.surface) {}\n"
            "/* Scaffold(modifier = Modifier.fillMaxSize()) {} */\n"
            'val doc = "Scaffold(containerColor = cs.surface)"\n'
            "fun Safe() {\n"
            "    Scaffold(\n"
            "        modifier = Modifier.fillMaxSize(),\n"
            "        contentWindowInsets = safeAreaChromeInsets(),\n"
            "    ) {}\n"
            "    Scaffold(contentWindowInsets = WindowInsets(0, 0, 0, 0)) {}\n"
            "    ShellScaffold(containerColor = cs.surface) {}\n"
            "}\n"
        )
        self.assertEqual(
            find_scaffold_insets_violations(
                good_source, "app/src/main/kotlin/app/linkpoint/viewer/ui/SafeScreen.kt"
            ),
            [],
        )

    # --- End-to-end check_repo on temporary directory ---

    def test_check_repo_scans_ui_and_main_trees(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            ui_dir = root / UI_KOTLIN_REL_PATH
            ui_dir.mkdir(parents=True)
            (ui_dir / "CleanScreen.kt").write_text(
                "package app.linkpoint.viewer.ui\n"
                "fun Clean() {\n"
                "    ThemedModalDialog(\n"
                "        onDismissRequest = {},\n"
                "        properties = DialogProperties(decorFitsSystemWindows = false),\n"
                "    ) {}\n"
                "    Scaffold(contentWindowInsets = safeAreaChromeInsets()) {}\n"
                "    ThemedIconButton(onClick = {}) {}\n"
                "    Modifier.widthIn(max = 460.dp).fillMaxWidth()\n"
                "}\n",
                encoding="utf-8",
            )
            main_dir = root / MAIN_KOTLIN_REL_PATH / "app/linkpoint/viewer"
            main_dir.mkdir(parents=True, exist_ok=True)
            (main_dir / "ModernApi.kt").write_text(
                "val ok = Build.VERSION_CODES.R\n",
                encoding="utf-8",
            )

            violations, ui_count, main_count = check_repo(root)
            self.assertEqual(violations, [])
            self.assertEqual(ui_count, 1)
            self.assertEqual(main_count, 2)

            # Introduce violations in main tree (outside viewer/ui)
            (main_dir / "LegacyApi.kt").write_text(
                "val bad = Build.VERSION_CODES.Q\n"
                "val badDialog = DialogProperties(usePlatformDefaultWidth = false)\n"
                "fun badScaffold() { Scaffold(containerColor = cs.surface) {} }\n",
                encoding="utf-8",
            )
            violations, _, _ = check_repo(root)
            self.assertEqual(len(violations), 3)
            self.assertTrue(any("Build.VERSION_CODES.Q" in v for v in violations))
            self.assertTrue(any("decorFitsSystemWindows = false" in v for v in violations))
            self.assertTrue(any("contentWindowInsets" in v for v in violations))


if __name__ == "__main__":
    unittest.main()
