#!/usr/bin/env bash
# Shared repository guardrail check for Linkpoint-Android:
#   1. Verifies file existence, on-disk execute permissions, and Git index mode 100755
#      for all required executable scripts/hooks (including .githooks/pre-push).
#   2. Verifies Gradle wrapper distributionSha256Sum (gradle-wrapper.properties) and
#      gradle-wrapper.jar SHA-256 checksums.
#   3. Runs the GitHub Actions SHA-pinning check (tools/ci/check_pinned_actions.sh).
#   4. Validates .github/dependabot.yml schema, no Gradle wildcard "*" catch-all group,
#      minor/patch-only grouping, isolation of high-risk toolchain updates, and parity
#      between `# dependabot-hold:` markers in gradle/libs.versions.toml and Gradle ignore rules.
#   5. Validates .github/rulesets/main-protection.json (including pull_request
#      review thread resolution and stale review dismissal),
#      .github/rulesets/shared-branches-protection.json (non_fast_forward on shared
#      branches without deletion or pull_request rules),
#      .github/rulesets/sync-branches-protection.json (deletion protection on
#      import-build and tests-only without pull_request or non_fast_forward rules,
#      matching BASE_PROTECTED_BRANCHES in tools/ci/prune_merged_branches.py),
#      .coderabbit.yaml request_changes_workflow, and .githooks/pre-push ancestry checks.
#   6. Validates every .github/workflows/*.yml actions/upload-artifact step scopes
#      its artifact name with github.run_attempt (directly or via a step output)
#      or sets overwrite: true so workflow reruns do not fail with HTTP 409.
#   7. Validates .githooks/pre-commit, AGENTS.md, docs/AUTO-PUBLISH.md, and README.md
#      parity against .github/actions/setup-android-sdk/action.yml (SDK package and
#      cache key), .github/workflows/reusable-verify.yml (key Gradle tasks, GMD
#      instrumentation command, unconditional tools/ci/check_repo_guardrails.sh execution
#      in preflight, and needs: [preflight] on every downstream verification job),
#      .github/workflows/refresh-verification-metadata.yml (:app:assembleDebugAndroidTest
#      in local --write-verification-metadata commands), .github/rulesets/main-protection.json
#      (all required status checks listed in docs/AUTO-PUBLISH.md), and
#      .github/workflows/publish.yml (no stale push-triggered publishing claims when
#      publish.yml has no push trigger).
#   8. Validates .github/workflows/publish.yml gates the build job behind
#      needs: [verify], if: github.ref == 'refs/heads/main', and
#      environment: production-release so unreviewed branches cannot access
#      production signing secrets.
#   9. Rejects any .github/workflows/*.yml declaring pull_request_target under on.
#  10. Verifies every workflow installing or caching Android SDK packages uses
#      ./.github/actions/setup-android-sdk instead of inline sdkmanager/cache steps.
#  11. Verifies all actions/cache* references across .github/workflows/*.yml and
#      .github/actions/*/action.yml pin one uniform 40-character commit SHA.
#  12. Verifies XML well-formedness for app/src/main/AndroidManifest.xml,
#      all *.xml files under app/src/main/res/, and gradle/verification-metadata.xml
#      using Python's xml.etree.ElementTree.
#  13. Enforces the source-scraping unit test ratchet allowlist via
#      tools/ci/check_source_scraping_tests.py and tools/ci/source_scraping_test_allowlist.txt.
#  14. Enforces the repository no-R8 build policy (Dec 15, 2026 directive): rejects
#      isMinifyEnabled = true, isShrinkResources = true, proguardFiles, testProguardFile,
#      minifiedDebug in Gradle scripts (after stripping comments), tracked/working *.pro
#      files, and audit_r8_outputs.py / minifiedDebug references in .github/workflows/*.yml.
#  15. Rejects bare apt-get invocations in .github/workflows/*.yml so Linux package
#      installation uses retried noninteractive helper scripts.
#  16. Enforces the minimal import-build file budget (<= 999 files, warning >= 900)
#      via tools/ci/check_import_build_budget.py.
#  17. Validates .github/workflows/ruleset-sync.yml is manual workflow_dispatch-only,
#      keeps top-level permissions at contents: read, pins every external action by
#      40-character SHA, defaults dry_run to true, restricts execution to
#      refs/heads/main, and targets the ruleset-admin environment for live apply.

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
cd "$REPO_ROOT"

REQUIRED_EXECUTABLES=(
    "gradlew"
    ".githooks/pre-commit"
    ".githooks/pre-push"
    "tools/compile_materials.sh"
    "tools/ci/setup_filament_matc.sh"
    "tools/ci/check_pinned_actions.sh"
    "tools/ci/check_repo_guardrails.sh"
    "tools/ci/apply_main_ruleset.sh"
    "tools/ci/check_main_merge_commit.sh"
    "tools/ci/sort_string_catalogs.py"
    "tools/ci/audit_open_prs.py"
    "tools/ci/check_import_build_budget.py"
    "tools/ci/check_source_scraping_tests.py"
    "tools/ci/prune_merged_branches.py"
    "tools/ci/prune_merged_branches.sh"
    "tools/ci/summarize_verification_diff.py"
    "tools/ci/verify_apk_native_alignment.py"
    "tools/opensim/install_libgdiplus.sh"
)

in_git_repo=false
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
    in_git_repo=true
fi

violations=0

check_exec_file() {
    local path="$1"

    if [ ! -f "$path" ]; then
        echo "check_repo_guardrails error: required file '$path' is missing." >&2
        violations=$((violations + 1))
        return
    fi

    if [ ! -x "$path" ]; then
        echo "check_repo_guardrails error: '$path' is not executable on disk." >&2
        echo "Fix with: chmod +x $path && git update-index --chmod=+x $path" >&2
        violations=$((violations + 1))
    fi

    if [ "$in_git_repo" = true ]; then
        local stage_lines
        stage_lines="$(git ls-files --stage -- "$path" || true)"
        if [ -z "$stage_lines" ]; then
            echo "check_repo_guardrails error: '$path' is not tracked in the git index (expected mode 100755)." >&2
            echo "Fix with: chmod +x $path && git add --chmod=+x $path" >&2
            violations=$((violations + 1))
        else
            while IFS= read -r stage_line; do
                [ -z "$stage_line" ] && continue
                local mode="${stage_line%% *}"
                if [ "$mode" != "100755" ]; then
                    echo "check_repo_guardrails error: '$path' has git index mode $mode (expected 100755)." >&2
                    echo "Fix with: chmod +x $path && git update-index --chmod=+x $path" >&2
                    violations=$((violations + 1))
                fi
            done <<< "$stage_lines"
        fi
    fi
}

for req_file in "${REQUIRED_EXECUTABLES[@]}"; do
    check_exec_file "$req_file"
done

if [ "$violations" -gt 0 ]; then
    exit 1
fi

echo "[check_repo_guardrails] OK: all ${#REQUIRED_EXECUTABLES[@]} required files exist, are executable on disk, and have git index mode 100755."

# Verify Gradle wrapper distributionSha256Sum and gradle-wrapper.jar SHA-256 before invoking ./gradlew.
EXPECTED_DIST_SHA256="b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b"
EXPECTED_WRAPPER_JAR_SHA256="621008afc4f5d59357fcf06ffa644dd5aade5e091bdc363742710445f73cdaf8"
WRAPPER_PROPS="gradle/wrapper/gradle-wrapper.properties"
WRAPPER_JAR="gradle/wrapper/gradle-wrapper.jar"

if [ ! -f "$WRAPPER_PROPS" ]; then
    echo "check_repo_guardrails error: required file '$WRAPPER_PROPS' is missing." >&2
    exit 1
fi

ACTUAL_DIST_SHA256="$(sed -nE 's/^[[:space:]]*distributionSha256Sum[[:space:]]*=[[:space:]]*([0-9a-fA-F]+)[[:space:]]*$/\1/p' "$WRAPPER_PROPS" | tr -d '\r' | tail -n 1)"
if [ -z "$ACTUAL_DIST_SHA256" ]; then
    echo "check_repo_guardrails error: '$WRAPPER_PROPS' is missing distributionSha256Sum." >&2
    echo "Expected: distributionSha256Sum=$EXPECTED_DIST_SHA256" >&2
    exit 1
fi
if [ "$ACTUAL_DIST_SHA256" != "$EXPECTED_DIST_SHA256" ]; then
    echo "check_repo_guardrails error: '$WRAPPER_PROPS' distributionSha256Sum mismatch." >&2
    echo "  actual:   $ACTUAL_DIST_SHA256" >&2
    echo "  expected: $EXPECTED_DIST_SHA256" >&2
    exit 1
fi

if [ ! -f "$WRAPPER_JAR" ]; then
    echo "check_repo_guardrails error: required file '$WRAPPER_JAR' is missing." >&2
    exit 1
fi

if command -v sha256sum >/dev/null 2>&1; then
    ACTUAL_WRAPPER_JAR_SHA256="$(sha256sum "$WRAPPER_JAR" | awk '{print $1}')"
elif command -v shasum >/dev/null 2>&1; then
    ACTUAL_WRAPPER_JAR_SHA256="$(shasum -a 256 "$WRAPPER_JAR" | awk '{print $1}')"
else
    echo "check_repo_guardrails error: neither sha256sum nor shasum is available to verify '$WRAPPER_JAR'." >&2
    exit 1
fi

if [ "$ACTUAL_WRAPPER_JAR_SHA256" != "$EXPECTED_WRAPPER_JAR_SHA256" ]; then
    echo "check_repo_guardrails error: '$WRAPPER_JAR' SHA-256 mismatch." >&2
    echo "  actual:   $ACTUAL_WRAPPER_JAR_SHA256" >&2
    echo "  expected: $EXPECTED_WRAPPER_JAR_SHA256" >&2
    exit 1
fi

echo "[check_repo_guardrails] OK: Gradle wrapper distributionSha256Sum and gradle-wrapper.jar SHA-256 verified."

# Verify XML well-formedness for AndroidManifest.xml, app/src/main/res/**/*.xml, and gradle/verification-metadata.xml.
if ! command -v python3 >/dev/null 2>&1; then
    echo "check_repo_guardrails error: python3 is required to validate XML files but was not found on PATH." >&2
    exit 1
fi
if ! python3 -c 'import sys, xml.etree.ElementTree as ET
from pathlib import Path

repo_root = Path(sys.argv[1])
required_files = (
    "app/src/main/AndroidManifest.xml",
    "gradle/verification-metadata.xml",
)
res_rel = "app/src/main/res"

errors: list[str] = []
xml_files: list[Path] = []

for rel in required_files:
    path = repo_root / rel
    if not path.is_file():
        errors.append(f"check_repo_guardrails error: required file '\''{rel}'\'' is missing.")
    else:
        xml_files.append(path)

res_dir = repo_root / res_rel
if not res_dir.is_dir():
    errors.append(f"check_repo_guardrails error: required directory '\''{res_rel}'\'' is missing.")
else:
    res_xml = sorted(
        (p for p in res_dir.rglob("*.xml") if not p.is_dir()),
        key=lambda p: p.relative_to(repo_root).as_posix(),
    )
    if not res_xml:
        errors.append(f"check_repo_guardrails error: required directory '\''{res_rel}'\'' contains no XML files.")
    else:
        xml_files.extend(res_xml)

xml_files.sort(key=lambda p: p.relative_to(repo_root).as_posix())

for xml_path in xml_files:
    rel = xml_path.relative_to(repo_root).as_posix()
    try:
        ET.parse(xml_path)
    except ET.ParseError as exc:
        line, col = exc.position
        if line is not None and col is not None:
            errors.append(
                f"check_repo_guardrails error: {rel} is not well-formed XML (line {line}, column {col}): {exc}"
            )
        else:
            errors.append(f"check_repo_guardrails error: {rel} is not well-formed XML: {exc}")
    except OSError as exc:
        errors.append(f"check_repo_guardrails error: {rel} could not be read: {exc}")

if errors:
    for err in errors:
        sys.stderr.write(f"{err}\n")
    sys.exit(1)

print(
    f"[check_repo_guardrails] OK: {len(xml_files)} XML files are well-formed "
    "(app/src/main/AndroidManifest.xml, app/src/main/res/**/*.xml, gradle/verification-metadata.xml)."
)
' "$REPO_ROOT"; then
    exit 1
fi

./tools/ci/check_pinned_actions.sh
./tools/ci/check_source_scraping_tests.py --repo-root "$REPO_ROOT"
./tools/ci/check_import_build_budget.py --repo-root "$REPO_ROOT"

python3 ./tools/ci/sort_string_catalogs.py --check

ruby -ryaml -rjson -e '
repo_root = ARGV[0]
errors = []

# 1. Validate .github/dependabot.yml
dependabot_path = File.join(repo_root, ".github", "dependabot.yml")
dependabot = YAML.safe_load(File.read(dependabot_path), permitted_classes: [], aliases: false)

errors << "dependabot.yml: version must be 2" unless dependabot.is_a?(Hash) && dependabot["version"] == 2
updates = dependabot["updates"]
errors << "dependabot.yml: updates must be a non-empty array" unless updates.is_a?(Array) && !updates.empty?

if updates.is_a?(Array)
  gh_actions = updates.find { |u| u["package-ecosystem"] == "github-actions" }
  if gh_actions.nil?
    errors << "dependabot.yml: missing github-actions ecosystem"
  else
    gh_groups = gh_actions["groups"] || {}
    gh_group = gh_groups["github-actions"]
    if gh_group.nil?
      errors << "dependabot.yml: missing github-actions group"
    else
      ut = (gh_group["update-types"] || []).sort
      unless ut == %w[minor patch]
        errors << "dependabot.yml: github-actions group update-types must be [minor, patch], got #{ut.inspect}"
      end
    end
  end

  gradle = updates.find { |u| u["package-ecosystem"] == "gradle" }
  if gradle.nil?
    errors << "dependabot.yml: missing gradle ecosystem"
  else
    groups = gradle["groups"] || {}
    if groups.empty?
      errors << "dependabot.yml: gradle must define risk-tiered groups"
    end

    lockstep_groups = %w[kotlin-plugins filament-runtime]

    groups.each do |name, cfg|
      patterns = cfg["patterns"] || []
      if patterns.include?("*")
        errors << "dependabot.yml: gradle group #{name.inspect} must not use wildcard pattern \"*\""
      end
      next if lockstep_groups.include?(name)

      ut = (cfg["update-types"] || []).sort
      unless ut == %w[minor patch]
        errors << "dependabot.yml: gradle group #{name.inspect} update-types must be [minor, patch], got #{ut.inspect}"
      end
    end

    matching_groups = lambda do |dep|
      groups.select do |_name, cfg|
        pats = cfg["patterns"] || []
        excl = cfg["exclude-patterns"] || []
        pats.any? { |p| File.fnmatch?(p, dep) } && excl.none? { |e| File.fnmatch?(e, dep) }
      end.keys
    end

    # Standalone high-risk toolchain & networking dependencies MUST NOT match any group.
    isolated_deps = [
      "com.android.application",
      "com.android.tools.build:gradle",
      "com.google.devtools.ksp",
      "gradle",
      "org.gradle:gradle-wrapper",
      "com.squareup.okhttp3:okhttp",
      "com.diffplug.spotless"
    ]
    isolated_deps.each do |dep|
      matched = matching_groups.call(dep)
      unless matched.empty?
        errors << "dependabot.yml: high-risk dependency #{dep.inspect} must not match any group, matched #{matched.inspect}"
      end
    end

    # Tightly coupled multi-artifact ecosystems MUST match ONLY their dedicated lockstep group.
    expected_lockstep = {
      "org.jetbrains.kotlin.android" => "kotlin-plugins",
      "org.jetbrains.kotlin.jvm" => "kotlin-plugins",
      "org.jetbrains.kotlin.plugin.compose" => "kotlin-plugins",
      "org.jetbrains.kotlin.plugin.serialization" => "kotlin-plugins",
      "com.google.android.filament:filament-android" => "filament-runtime",
      "com.google.android.filament:filamat-android" => "filament-runtime"
    }
    expected_lockstep.each do |dep, expected_group|
      matched = matching_groups.call(dep)
      unless matched == [expected_group]
        errors << "dependabot.yml: lockstep dependency #{dep.inspect} expected group #{expected_group.inspect}, matched #{matched.inspect}"
      end
    end

    # Routine libraries MUST match their expected minor/patch group.
    expected_grouped = {
      "androidx.compose:compose-bom" => "androidx",
      "androidx.activity:activity-compose" => "androidx",
      "androidx.lifecycle:lifecycle-runtime-compose" => "androidx",
      "androidx.media3:media3-exoplayer" => "androidx",
      "org.jetbrains.kotlinx:kotlinx-coroutines-core" => "kotlinx",
      "org.jetbrains.kotlinx:kotlinx-serialization-json" => "kotlinx",
      "io.coil-kt.coil3:coil-compose" => "app-libraries",
      "io.getstream:stream-webrtc-android" => "app-libraries",
      "junit:junit" => "app-libraries",
      "org.json:json" => "app-libraries"
    }
    expected_grouped.each do |dep, expected_group|
      matched = matching_groups.call(dep)
      unless matched == [expected_group]
        errors << "dependabot.yml: routine dependency #{dep.inspect} expected group #{expected_group.inspect}, matched #{matched.inspect}"
      end
    end

    # Parse structured `# dependabot-hold:` markers from gradle/libs.versions.toml
    # and enforce bidirectional parity with gradle ignore rules in .github/dependabot.yml.
    catalog_path = File.join(repo_root, "gradle", "libs.versions.toml")
    if !File.exist?(catalog_path)
      errors << "gradle/libs.versions.toml: file not found"
    else
      section = nil
      holds = []
      ref_modules = Hash.new { |h, k| h[k] = [] }

      File.readlines(catalog_path, chomp: true).each_with_index do |raw_line, idx|
        line_no = idx + 1
        stripped = raw_line.strip
        next if stripped.empty?

        if stripped =~ /^\[([a-zA-Z0-9_.-]+)\]\s*(?:#.*)?$/
          section = Regexp.last_match(1)
          next
        end
        next if stripped.start_with?("#")

        case section
        when "versions"
          if raw_line =~ /^\s*([A-Za-z0-9_.-]+)\s*=\s*"([^"]+)"(?:\s*#\s*(.*))?$/
            key = Regexp.last_match(1)
            ver = Regexp.last_match(2)
            comment = (Regexp.last_match(3) || "").strip
            if comment.include?("dependabot-hold:")
              hold_body = comment.sub(/^.*?dependabot-hold:\s*/, "")
              fields = {}
              hold_body.scan(/([a-zA-Z0-9_-]+)="([^"]*)"/) do |k, v|
                fields[k] = v
              end
              missing_fields = %w[dependency max reason].select { |f| fields[f].nil? || fields[f].empty? }
              if !missing_fields.empty?
                errors << "gradle/libs.versions.toml:#{line_no}: dependabot-hold on #{key.inspect} is missing required field(s): #{missing_fields.join(", ")}"
              else
                if fields["max"] != ver
                  errors << "gradle/libs.versions.toml:#{line_no}: dependabot-hold on #{key.inspect} has max=#{fields["max"].inspect} but pinned version is #{ver.inspect}"
                end
                holds << {
                  key: key,
                  line: line_no,
                  dependency: fields["dependency"],
                  max: fields["max"],
                  sdk: fields["sdk"],
                  reason: fields["reason"]
                }
              end
            end
          elsif raw_line.include?("dependabot-hold:")
            errors << "gradle/libs.versions.toml:#{line_no}: malformed dependabot-hold entry"
          end
        when "libraries"
          if raw_line =~ /module\s*=\s*"([^"]+)"/ && raw_line =~ /version\.ref\s*=\s*"([^"]+)"/
            mod = raw_line[/module\s*=\s*"([^"]+)"/, 1]
            ref = raw_line[/version\.ref\s*=\s*"([^"]+)"/, 1]
            ref_modules[ref] << mod
          end
        when "plugins"
          if raw_line =~ /id\s*=\s*"([^"]+)"/ && raw_line =~ /version\.ref\s*=\s*"([^"]+)"/
            pid = raw_line[/id\s*=\s*"([^"]+)"/, 1]
            ref = raw_line[/version\.ref\s*=\s*"([^"]+)"/, 1]
            ref_modules[ref] << pid
          end
        end
      end

      holds.each do |hold|
        linked = ref_modules[hold[:key]]
        if linked.empty? || linked.none? { |m| File.fnmatch?(hold[:dependency], m) }
          errors << "gradle/libs.versions.toml:#{hold[:line]}: dependabot-hold dependency #{hold[:dependency].inspect} does not match any library/plugin referencing version key #{hold[:key].inspect} (found #{linked.inspect})"
        end
      end

      ignores = gradle["ignore"]
      if !ignores.nil? && !ignores.is_a?(Array)
        errors << "dependabot.yml: gradle ignore must be an array"
        ignores = []
      end
      ignores ||= []

      holds.each do |hold|
        expected_constraint = ">#{hold[:max]}"
        matching_ignore = ignores.find do |ig|
          ig.is_a?(Hash) &&
            ig["dependency-name"] == hold[:dependency] &&
            ig["versions"].is_a?(Array) &&
            ig["versions"].include?(expected_constraint)
        end
        if matching_ignore.nil?
          sdk_clause = hold[:sdk] && !hold[:sdk].empty? ? " for #{hold[:sdk]}" : ""
          errors << "dependabot.yml: missing gradle ignore rule for held dependency #{hold[:dependency].inspect} with version constraint #{expected_constraint.inspect} (held in gradle/libs.versions.toml:#{hold[:line]} key #{hold[:key].inspect}#{sdk_clause}: #{hold[:reason]})"
        end
      end

      ignores.each_with_index do |ig, idx|
        unless ig.is_a?(Hash) && ig["dependency-name"].is_a?(String) && ig["versions"].is_a?(Array) && !ig["versions"].empty?
          errors << "dependabot.yml: gradle ignore[#{idx}] must define dependency-name and non-empty versions array"
          next
        end
        dep_name = ig["dependency-name"]
        matching_hold = holds.find do |hold|
          hold[:dependency] == dep_name && ig["versions"].include?(">#{hold[:max]}")
        end
        if matching_hold.nil?
          errors << "dependabot.yml: gradle ignore rule for #{dep_name.inspect} (#{ig["versions"].inspect}) has no matching `# dependabot-hold:` annotation in gradle/libs.versions.toml"
        end
      end
    end
  end
end

# 2. Validate .github/rulesets/main-protection.json against workflows
ruleset_path = File.join(repo_root, ".github", "rulesets", "main-protection.json")
ruleset = JSON.parse(File.read(ruleset_path))

errors << "main-protection.json: target must be branch" unless ruleset["target"] == "branch"
errors << "main-protection.json: enforcement must be active" unless ruleset["enforcement"] == "active"
errors << "main-protection.json: bypass_actors must be empty" unless ruleset["bypass_actors"] == []

includes = ruleset.dig("conditions", "ref_name", "include") || []
errors << "main-protection.json: ref_name.include must contain refs/heads/main" unless includes.include?("refs/heads/main")

rules = ruleset["rules"] || []
rule_types = rules.map { |r| r["type"] }
%w[deletion non_fast_forward pull_request required_status_checks merge_queue].each do |req_type|
  errors << "main-protection.json: missing required rule #{req_type.inspect}" unless rule_types.include?(req_type)
end

pr_rule = rules.find { |r| r["type"] == "pull_request" }
if pr_rule
  pr_params = pr_rule["parameters"] || {}
  %w[require_code_owner_review dismiss_stale_reviews_on_push required_review_thread_resolution].each do |flag|
    unless pr_params[flag] == true
      errors << "main-protection.json: pull_request.#{flag} must be true (got #{pr_params[flag].inspect})"
    end
  end
end

mq = rules.find { |r| r["type"] == "merge_queue" }
if mq
  mq_params = mq["parameters"] || {}
  expected_mq = {
    "grouping_strategy" => "ALLGREEN",
    "merge_method" => "MERGE",
    "check_response_timeout_minutes" => 60,
    "max_entries_to_build" => 5,
    "max_entries_to_merge" => 5,
    "min_entries_to_merge" => 1,
    "min_entries_to_merge_wait_minutes" => 2
  }
  expected_mq.each do |key, expected_val|
    actual_val = mq_params[key]
    unless actual_val == expected_val
      errors << "main-protection.json: merge_queue.#{key} must be #{expected_val.inspect}, got #{actual_val.inspect}"
    end
  end
end

rsc = rules.find { |r| r["type"] == "required_status_checks" }
required_status_check_contexts = []
if rsc
  params = rsc["parameters"] || {}
  unless params["strict_required_status_checks_policy"] == true
    errors << "main-protection.json: strict_required_status_checks_policy must be true"
  end

  workflow_job_names = []
  %w[ci.yml opensim-live.yml].each do |wf_name|
    wf = YAML.safe_load(File.read(File.join(repo_root, ".github", "workflows", wf_name)), permitted_classes: [Symbol], aliases: true)
    (wf["jobs"] || {}).each do |job_id, job|
      next unless job.is_a?(Hash)

      if job["uses"].is_a?(String) && job["uses"].start_with?("./.github/workflows/")
        caller_label = job["name"] || job_id
        callee_path = File.join(repo_root, job["uses"].delete_prefix("./"))
        if File.exist?(callee_path)
          callee = YAML.safe_load(File.read(callee_path), permitted_classes: [Symbol], aliases: true)
          (callee["jobs"] || {}).each_value do |callee_job|
            workflow_job_names << "#{caller_label} / #{callee_job["name"]}" if callee_job.is_a?(Hash) && callee_job["name"]
          end
        else
          errors << "#{wf_name}: reusable workflow #{job["uses"].inspect} does not exist"
        end
      elsif job["name"]
        workflow_job_names << job["name"]
      end
    end
  end

  expected_contexts = [
    "verify / Sensitive Path Gate",
    "verify / Verify Gate",
    "OpenSim Live Gate"
  ]
  actual_contexts = (params["required_status_checks"] || []).map { |c| c["context"] }
  required_status_check_contexts = actual_contexts
  unless actual_contexts.sort == expected_contexts.sort
    errors << "main-protection.json: required_status_checks must be #{expected_contexts.inspect}, got #{actual_contexts.inspect}"
  end
  actual_contexts.each do |ctx|
    unless workflow_job_names.include?(ctx)
      errors << "main-protection.json: required status check #{ctx.inspect} does not match any job name in ci.yml/reusable-verify.yml/opensim-live.yml"
    end
  end
end

# 2b. Validate .github/rulesets/shared-branches-protection.json
shared_branch_patterns = %w[
  refs/heads/stitch/*
  refs/heads/fix/*
  refs/heads/feature/*
  refs/heads/release/*
  refs/heads/dependabot/*
]
shared_ruleset_path = File.join(repo_root, ".github", "rulesets", "shared-branches-protection.json")
if !File.exist?(shared_ruleset_path)
  errors << "shared-branches-protection.json: file not found"
else
  shared_ruleset = JSON.parse(File.read(shared_ruleset_path))
  errors << "shared-branches-protection.json: target must be branch" unless shared_ruleset["target"] == "branch"
  errors << "shared-branches-protection.json: enforcement must be active" unless shared_ruleset["enforcement"] == "active"
  errors << "shared-branches-protection.json: bypass_actors must be empty" unless shared_ruleset["bypass_actors"] == []

  shared_includes = shared_ruleset.dig("conditions", "ref_name", "include") || []
  shared_branch_patterns.each do |pattern|
    unless shared_includes.include?(pattern)
      errors << "shared-branches-protection.json: ref_name.include missing #{pattern.inspect}"
    end
  end

  shared_rules = shared_ruleset["rules"] || []
  shared_rule_types = shared_rules.map { |r| r["type"] }
  unless shared_rule_types.include?("non_fast_forward")
    errors << "shared-branches-protection.json: missing required rule \"non_fast_forward\""
  end
  %w[deletion pull_request].each do |forbidden_type|
    if shared_rule_types.include?(forbidden_type)
      errors << "shared-branches-protection.json: must exclude rule #{forbidden_type.inspect}"
    end
  end
end

# 2b2. Validate .github/rulesets/sync-branches-protection.json and prune allowlist parity
sync_branch_refs = %w[
  refs/heads/import-build
  refs/heads/tests-only
]
sync_ruleset_path = File.join(repo_root, ".github", "rulesets", "sync-branches-protection.json")
if !File.exist?(sync_ruleset_path)
  errors << "sync-branches-protection.json: file not found"
else
  sync_ruleset = JSON.parse(File.read(sync_ruleset_path))
  errors << "sync-branches-protection.json: target must be branch" unless sync_ruleset["target"] == "branch"
  errors << "sync-branches-protection.json: enforcement must be active" unless sync_ruleset["enforcement"] == "active"
  errors << "sync-branches-protection.json: bypass_actors must be empty" unless sync_ruleset["bypass_actors"] == []

  sync_includes = sync_ruleset.dig("conditions", "ref_name", "include") || []
  sync_branch_refs.each do |ref|
    unless sync_includes.include?(ref)
      errors << "sync-branches-protection.json: ref_name.include missing #{ref.inspect}"
    end
  end

  sync_rules = sync_ruleset["rules"] || []
  sync_rule_types = sync_rules.map { |r| r["type"] }
  unless sync_rule_types.include?("deletion")
    errors << "sync-branches-protection.json: missing required rule \"deletion\""
  end
  %w[pull_request non_fast_forward].each do |forbidden_type|
    if sync_rule_types.include?(forbidden_type)
      errors << "sync-branches-protection.json: must exclude rule #{forbidden_type.inspect}"
    end
  end
end

prune_py_path = File.join(repo_root, "tools", "ci", "prune_merged_branches.py")
if !File.exist?(prune_py_path)
  errors << "tools/ci/prune_merged_branches.py: file not found"
else
  prune_py_text = File.read(prune_py_path, encoding: "UTF-8")
  base_protected_match = prune_py_text.match(/BASE_PROTECTED_BRANCHES[^=]*=\s*frozenset\(\s*\{(.*?)\}\s*\)/m)
  if !base_protected_match
    errors << "tools/ci/prune_merged_branches.py: missing BASE_PROTECTED_BRANCHES frozenset definition"
  else
    protected_entries = base_protected_match[1].gsub(/#.*$/, "").scan(/["\x27]([^"\x27]*)["\x27]/).flatten
    %w[import-build tests-only].each do |branch_name|
      unless protected_entries.include?(branch_name)
        errors << "tools/ci/prune_merged_branches.py: BASE_PROTECTED_BRANCHES missing #{branch_name.inspect}"
      end
    end
  end
end

# 2c. Validate .coderabbit.yaml review gating settings
coderabbit_path = File.join(repo_root, ".coderabbit.yaml")
if !File.exist?(coderabbit_path)
  errors << ".coderabbit.yaml: file not found"
else
  coderabbit = YAML.safe_load(File.read(coderabbit_path, encoding: "UTF-8"), permitted_classes: [], aliases: false)
  reviews_cfg = coderabbit.is_a?(Hash) ? coderabbit["reviews"] : nil
  if !reviews_cfg.is_a?(Hash)
    errors << ".coderabbit.yaml: missing reviews section"
  else
    unless reviews_cfg["request_changes_workflow"] == true
      errors << ".coderabbit.yaml: reviews.request_changes_workflow must be true"
    end
    unless reviews_cfg["profile"] == "assertive"
      errors << ".coderabbit.yaml: reviews.profile must be \"assertive\""
    end
    unless reviews_cfg.dig("auto_review", "enabled") == true
      errors << ".coderabbit.yaml: reviews.auto_review.enabled must be true"
    end
  end
end

# 2d. Validate .githooks/pre-push blocks main and enforces shared-branch ancestry checks
pre_push_path = File.join(repo_root, ".githooks", "pre-push")
pre_push_text = File.read(pre_push_path, encoding: "UTF-8")
unless pre_push_text.include?("refs/heads/main")
  errors << ".githooks/pre-push: must block direct pushes to refs/heads/main"
end
unless pre_push_text.include?("git merge-base --is-ancestor")
  errors << ".githooks/pre-push: must enforce non-fast-forward ancestry checks with git merge-base --is-ancestor"
end
shared_branch_patterns.each do |pattern|
  unless pre_push_text.include?(pattern)
    errors << ".githooks/pre-push: must enforce ancestry checks for shared branch pattern #{pattern.inspect}"
  end
end

# 2e. Validate .github/sensitive-paths.json schema and .github/CODEOWNERS parity
sensitive_policy_path = File.join(repo_root, ".github", "sensitive-paths.json")
codeowners_path = File.join(repo_root, ".github", "CODEOWNERS")
owner_re = /\A@[A-Za-z0-9_.-]+(?:\/[A-Za-z0-9_.-]+)?\z/
expected_codeowners = {}

if !File.exist?(sensitive_policy_path)
  errors << "sensitive-paths.json: required file .github/sensitive-paths.json is missing"
else
  begin
    policy = JSON.parse(File.read(sensitive_policy_path, encoding: "UTF-8"))
  rescue JSON::ParserError => e
    errors << "sensitive-paths.json: invalid JSON (#{e.message})"
    policy = nil
  end

  if policy && !policy.is_a?(Hash)
    errors << "sensitive-paths.json: root must be a JSON object"
  elsif policy
    unless policy["version"] == 1
      errors << "sensitive-paths.json: version must be 1 (got #{policy["version"].inspect})"
    end

    default_owners = policy["default_owners"]
    unless default_owners.is_a?(Array) && !default_owners.empty? && default_owners.all? { |o| o.is_a?(String) && o.match?(owner_re) }
      errors << "sensitive-paths.json: default_owners must be a non-empty array of GitHub @owner handles"
    end

    categories = policy["categories"]
    if !categories.is_a?(Hash) || categories.empty?
      errors << "sensitive-paths.json: categories must be a non-empty object"
    else
      %w[core_protocol filament_rendering security].each do |req_cat|
        unless categories.key?(req_cat)
          errors << "sensitive-paths.json: missing required category #{req_cat.inspect}"
        end
      end

      categories.each do |cat_name, cfg|
        unless cfg.is_a?(Hash)
          errors << "sensitive-paths.json: category #{cat_name.inspect} must be an object"
          next
        end
        desc = cfg["description"]
        unless desc.is_a?(String) && !desc.strip.empty?
          errors << "sensitive-paths.json: category #{cat_name.inspect} must have a non-empty description"
        end
        owners = cfg["owners"]
        unless owners.is_a?(Array) && !owners.empty? && owners.all? { |o| o.is_a?(String) && o.match?(owner_re) }
          errors << "sensitive-paths.json: category #{cat_name.inspect} must define valid GitHub @owner handles"
        end
        paths = cfg["paths"]
        if !paths.is_a?(Array) || paths.empty?
          errors << "sensitive-paths.json: category #{cat_name.inspect} must define a non-empty paths array"
        else
          seen_in_cat = {}
          paths.each do |p|
            if !p.is_a?(String) || p.strip.empty? || p != p.strip || p.start_with?("/") || p.match?(/\s/)
              errors << "sensitive-paths.json: category #{cat_name.inspect} has invalid path pattern #{p.inspect}"
              next
            end
            if seen_in_cat[p]
              errors << "sensitive-paths.json: category #{cat_name.inspect} has duplicate path pattern #{p.inspect}"
              next
            end
            seen_in_cat[p] = true
            co_pattern = p.start_with?("**/") ? p : "/#{p}"
            expected_codeowners[co_pattern] ||= []
            (owners.is_a?(Array) ? owners : []).each do |o|
              expected_codeowners[co_pattern] << o unless expected_codeowners[co_pattern].include?(o)
            end
          end
        end
      end

      sec_paths = categories.dig("security", "paths")
      if sec_paths.is_a?(Array)
        %w[
          .github/workflows/
          .github/actions/
          .github/rulesets/
          .revyl/
          tools/ci/
          tools/opensim/
          tools/compile_materials.sh
          build.gradle.kts
          settings.gradle.kts
          gradlew
          gradlew.bat
          gradle/wrapper/
          gradle/verification-metadata.xml
          gradle/verification-keyring.keys
          core/build.gradle.kts
          mockgrid/build.gradle.kts
          .github/CODEOWNERS
          .github/sensitive-paths.json
        ].each do |req_sec_path|
          unless sec_paths.include?(req_sec_path)
            errors << "sensitive-paths.json: security category must protect #{req_sec_path.inspect}"
          end
        end
      end
    end
  end
end

if !File.exist?(codeowners_path)
  errors << "CODEOWNERS: required file .github/CODEOWNERS is missing"
else
  actual_codeowners = {}
  File.readlines(codeowners_path, chomp: true, encoding: "UTF-8").each_with_index do |raw_line, idx|
    line_no = idx + 1
    stripped = raw_line.strip
    next if stripped.empty? || stripped.start_with?("#")

    tokens = stripped.split(/\s+/)
    if tokens.length < 2
      errors << "CODEOWNERS:#{line_no}: entry must specify a path pattern and at least one @owner (got #{stripped.inspect})"
      next
    end
    pattern = tokens[0]
    owners = tokens[1..]
    invalid_owners = owners.reject { |o| o.match?(owner_re) }
    unless invalid_owners.empty?
      errors << "CODEOWNERS:#{line_no}: invalid owner handle(s) #{invalid_owners.inspect} for pattern #{pattern.inspect}"
    end
    if actual_codeowners.key?(pattern)
      errors << "CODEOWNERS:#{line_no}: duplicate pattern #{pattern.inspect}"
    else
      actual_codeowners[pattern] = owners
    end
  end

  unless expected_codeowners.empty?
    expected_codeowners.each do |pattern, exp_owners|
      if !actual_codeowners.key?(pattern)
        errors << "CODEOWNERS: missing pattern #{pattern.inspect} required by .github/sensitive-paths.json"
      elsif actual_codeowners[pattern] != exp_owners
        errors << "CODEOWNERS: owners mismatch for #{pattern.inspect} (expected #{exp_owners.inspect}, got #{actual_codeowners[pattern].inspect})"
      end
    end
    actual_codeowners.each_key do |pattern|
      unless expected_codeowners.key?(pattern)
        errors << "CODEOWNERS: unexpected pattern #{pattern.inspect} not present in .github/sensitive-paths.json"
      end
    end
  end
end

# 2f. Validate tools/ci/sensitive_paths.py, tools/ci/audit_open_prs.py, and tools/ci/detect_ci_changes.py shared policy parity
sensitive_module_path = File.join(repo_root, "tools", "ci", "sensitive_paths.py")
audit_script_path = File.join(repo_root, "tools", "ci", "audit_open_prs.py")
detect_script_path = File.join(repo_root, "tools", "ci", "detect_ci_changes.py")

unless File.exist?(sensitive_module_path)
  errors << "sensitive_paths.py: required shared module tools/ci/sensitive_paths.py is missing"
end

if !File.exist?(audit_script_path)
  errors << "audit_open_prs.py: required file tools/ci/audit_open_prs.py is missing"
else
  audit_text = File.read(audit_script_path, encoding: "UTF-8")
  unless audit_text.match?(/^\s*(?:import\s+sensitive_paths\b|from\s+sensitive_paths\s+import\b)/)
    errors << "audit_open_prs.py: must import shared tools/ci/sensitive_paths.py policy loader"
  end
  if audit_text.match?(/\bPROTECTED_PATH_(?:PREFIXES|GLOBS)\b/)
    errors << "audit_open_prs.py: must not define hardcoded PROTECTED_PATH_PREFIXES or PROTECTED_PATH_GLOBS tuples"
  end

  expected_merge_method = mq && mq["parameters"].is_a?(Hash) ? mq["parameters"]["merge_method"].to_s.upcase : "MERGE"
  sq = 39.chr
  if (match = audit_text.match(/^\s*DEFAULT_MERGE_METHOD\s*=\s*["\x27]([^"\x27]+)["\x27]/))
    actual_merge_method = match[1]
    if actual_merge_method != expected_merge_method
      errors << "audit_open_prs.py: DEFAULT_MERGE_METHOD must match main-protection.json merge_queue.merge_method (#{sq}#{expected_merge_method}#{sq}), got #{sq}#{actual_merge_method}#{sq}"
    end
  else
    errors << "audit_open_prs.py: DEFAULT_MERGE_METHOD must match main-protection.json merge_queue.merge_method (#{sq}#{expected_merge_method}#{sq}), got nil"
  end
end

if File.exist?(detect_script_path)
  detect_text = File.read(detect_script_path, encoding: "UTF-8")
  unless detect_text.match?(/^\s*(?:import\s+sensitive_paths\b|from\s+sensitive_paths\s+import\b)/)
    errors << "detect_ci_changes.py: must import shared tools/ci/sensitive_paths.py policy loader"
  end
end
# 3. Validate every .github/workflows/*.yml triggers, Android SDK cache keys, and rerun-safe artifact uploads
expected_sdk_cache_key = "android-sdk-linux-37.0-37.0.0-ndk-28.2.13676358-v1"
workflow_paths = Dir.glob(File.join(repo_root, ".github", "workflows", "*.yml")).sort
errors << "workflows: no .github/workflows/*.yml files found" if workflow_paths.empty?

step_output_encodes_run_attempt = lambda do |preceding_steps, step_id, output_key|
  producer = preceding_steps.find { |s| s.is_a?(Hash) && s["id"].to_s == step_id }
  next false unless producer

  run_script = producer["run"].to_s
  next false if run_script.empty?
  next false unless run_script.match?(/\b#{Regexp.escape(output_key)}=/)

  next true if run_script.include?("github.run_attempt")

  env_vars = producer["env"]
  next false unless env_vars.is_a?(Hash)

  env_vars.any? do |env_key, env_val|
    env_val.to_s.include?("github.run_attempt") &&
      run_script.match?(/(?:\$\{#{Regexp.escape(env_key.to_s)}\}|\$#{Regexp.escape(env_key.to_s)}\b)/)
  end
end

workflow_paths.each do |wf_path|
  wf_name = File.basename(wf_path)
  wf = YAML.safe_load(File.read(wf_path, encoding: "UTF-8"), permitted_classes: [Symbol], aliases: true)
  unless wf.is_a?(Hash)
    errors << "#{wf_name}: workflow YAML must parse to a mapping"
    next
  end

  triggers = wf.key?("on") ? wf["on"] : wf[true]
  trigger_names = case triggers
                  when Hash then triggers.keys.map(&:to_s)
                  when Array then triggers.map(&:to_s)
                  when String, Symbol then [triggers.to_s]
                  else []
                  end
  if trigger_names.include?("pull_request_target")
    errors << "#{wf_name}: must not use pull_request_target trigger (blocked on public repos by default; use issue_comment or workflow_dispatch)"
  end

  (wf["jobs"] || {}).each do |job_id, job|
    next unless job.is_a?(Hash)

    steps = job["steps"]
    next unless steps.is_a?(Array)

    steps.each_with_index do |step, idx|
      next unless step.is_a?(Hash)

      uses = step["uses"].to_s
      next unless uses.start_with?("actions/upload-artifact@")

      with_cfg = step["with"].is_a?(Hash) ? step["with"] : {}
      overwrite = with_cfg["overwrite"]
      next if overwrite == true || overwrite.to_s.strip.downcase == "true"

      artifact_name = with_cfg["name"].to_s
      next if artifact_name.include?("github.run_attempt")

      preceding_steps = steps[0...idx]
      encoded_in_output = artifact_name.scan(/\$\{\{\s*steps\.([A-Za-z0-9_-]+)\.outputs\.([A-Za-z0-9_-]+)\s*\}\}/).any? do |step_id, output_key|
        step_output_encodes_run_attempt.call(preceding_steps, step_id, output_key)
      end
      next if encoded_in_output

      step_label = step["name"] || "step ##{idx + 1}"
      errors << "#{wf_name} (job #{job_id}, #{step_label.inspect}): actions/upload-artifact must scope name with github.run_attempt (directly or via a step output) or set overwrite: true (got name=#{artifact_name.inspect})"
    end
  end
end

# 4. Validate .githooks/pre-commit, AGENTS.md, and docs parity against setup-android-sdk/action.yml and reusable-verify.yml
reusable_verify_path = File.join(repo_root, ".github", "workflows", "reusable-verify.yml")
reusable_verify_text = File.read(reusable_verify_path, encoding: "UTF-8")
reusable_verify = YAML.safe_load(reusable_verify_text, permitted_classes: [Symbol], aliases: true)
reusable_jobs = reusable_verify.is_a?(Hash) && reusable_verify["jobs"].is_a?(Hash) ? reusable_verify["jobs"] : {}
if reusable_jobs.empty?
  errors << "reusable-verify.yml: must define at least one job"
else
  preflight_job = reusable_jobs["preflight"]
  if !preflight_job.is_a?(Hash)
    errors << "reusable-verify.yml: must define a preflight job"
  else
    if preflight_job.key?("if")
      errors << "reusable-verify.yml (job preflight): must not set a job-level \"if\" condition (got #{preflight_job["if"].inspect})"
    end
    preflight_steps = preflight_job["steps"].is_a?(Array) ? preflight_job["steps"] : []
    guardrail_steps = preflight_steps.each_with_index.select do |step, _idx|
      step.is_a?(Hash) && step["run"].to_s.include?("tools/ci/check_repo_guardrails.sh")
    end
    if guardrail_steps.empty?
      errors << "reusable-verify.yml (job preflight): must include an unconditional step running tools/ci/check_repo_guardrails.sh"
    else
      guardrail_steps.each do |step, idx|
        if step.key?("if")
          step_label = step["name"] || "step ##{idx + 1}"
          errors << "reusable-verify.yml (job preflight, #{step_label.inspect}): step running tools/ci/check_repo_guardrails.sh must not set an \"if\" condition (got #{step["if"].inspect})"
        end
      end
    end
  end

  reusable_jobs.each do |job_id, job|
    next if job_id == "preflight"
    next unless job.is_a?(Hash)

    raw_needs = job["needs"]
    needs_list = case raw_needs
                 when Array then raw_needs.map(&:to_s)
                 when String then [raw_needs]
                 else []
                 end
    unless needs_list.include?("preflight")
      errors << "reusable-verify.yml (job #{job_id}): must declare needs: [preflight] (got #{raw_needs.inspect})"
    end
  end

  verify_gate_job = reusable_jobs["verify-gate"]
  if !verify_gate_job.is_a?(Hash)
    errors << "reusable-verify.yml: must define a verify-gate job"
  else
    verify_gate_if = verify_gate_job["if"]
    if !verify_gate_job.key?("if") || !verify_gate_if.is_a?(String) || verify_gate_if.strip.empty?
      errors << "reusable-verify.yml (job verify-gate): must declare a job-level \"if\" condition using !cancelled() (got #{verify_gate_if.inspect})"
    elsif verify_gate_if.match?(/\balways\s*\(\s*\)/) || !verify_gate_if.match?(/!\s*cancelled\s*\(\s*\)/)
      errors << "reusable-verify.yml (job verify-gate): job-level \"if\" condition must use !cancelled() and must not use always() (got #{verify_gate_if.inspect})"
    end
  end
end

ci_run_scripts = reusable_jobs.values.flat_map do |job|
  next [] unless job.is_a?(Hash) && job["steps"].is_a?(Array)

  job["steps"].map { |step| step.is_a?(Hash) ? step["run"].to_s : "" }
end.join("\n")

sdk_action_path = File.join(repo_root, ".github", "actions", "setup-android-sdk", "action.yml")
if !File.exist?(sdk_action_path)
  errors << ".github/actions/setup-android-sdk/action.yml: missing shared Android SDK setup composite action"
else
  sdk_action = YAML.safe_load(File.read(sdk_action_path, encoding: "UTF-8"), permitted_classes: [Symbol], aliases: true)
  sdk_action_steps = sdk_action.is_a?(Hash) && sdk_action["runs"].is_a?(Hash) ? sdk_action["runs"]["steps"] : nil
  sdk_cache_steps = (sdk_action_steps.is_a?(Array) ? sdk_action_steps : []).select do |s|
    s.is_a?(Hash) && s["uses"].to_s.start_with?("actions/cache@")
  end
  if sdk_cache_steps.empty?
    errors << ".github/actions/setup-android-sdk/action.yml: missing actions/cache step for Android SDK 37"
  else
    sdk_cache_steps.each_with_index do |step, idx|
      with_cfg = step["with"].is_a?(Hash) ? step["with"] : {}
      cache_key = with_cfg["key"].to_s.strip
      unless cache_key == expected_sdk_cache_key
        step_label = step["name"] || "step ##{idx + 1}"
        errors << ".github/actions/setup-android-sdk/action.yml (#{step_label.inspect}): Android SDK 37 cache key must be #{expected_sdk_cache_key.inspect} (got #{cache_key.inspect})"
      end
    end
  end
  sdk_action_scripts = sdk_action_steps.is_a?(Array) ? sdk_action_steps.map { |s| s.is_a?(Hash) ? s["run"].to_s : "" }.join("\n") : ""
  ci_sdk_packages = sdk_action_scripts.scan(/platforms;android-[0-9.]+/).uniq
  if ci_sdk_packages.length != 1
    errors << ".github/actions/setup-android-sdk/action.yml: expected exactly one Android SDK platform package token, found #{ci_sdk_packages.inspect}"
  else
    expected_sdk_pkg = ci_sdk_packages.first
    [".githooks/pre-commit", "AGENTS.md", "docs/AUTO-PUBLISH.md", "docs/android-kotlin-README.md"].each do |rel_path|
      file_text = File.read(File.join(repo_root, rel_path), encoding: "UTF-8")
      unless file_text.include?(expected_sdk_pkg)
        errors << "#{rel_path}: must reference active CI Android SDK package #{expected_sdk_pkg.inspect}"
      end
      stale_pkgs = file_text.scan(/platforms;android-[0-9.]+/).uniq - [expected_sdk_pkg]
      unless stale_pkgs.empty?
        errors << "#{rel_path}: references stale Android SDK package(s) #{stale_pkgs.inspect} (expected #{expected_sdk_pkg.inspect})"
      end
    end
  end
end

required_ci_tasks = %w[
  :core:compileBenchmarkTestKotlin
  :core:compileLiveTestKotlin
  :mockgrid:test
  :mockgrid:runOar
  :app:verifyDesignTokensParity
  :app:testNativeTexcomp
  :app:testNativeJ2k
  :app:compileDebugAndroidTestKotlin
]
required_ci_tasks.each do |task|
  unless ci_run_scripts.include?(task)
    errors << "reusable-verify.yml: expected active CI task #{task.inspect} not found in workflow steps"
  end
end

required_local_checks = [
  "python3 -m unittest discover -s tools/ci",
  "python3 -m unittest discover -s tools/opensim"
]

[".githooks/pre-commit", "AGENTS.md"].each do |rel_path|
  file_text = File.read(File.join(repo_root, rel_path), encoding: "UTF-8")
  required_ci_tasks.each do |task|
    unless file_text.include?(task)
      errors << "#{rel_path}: missing required CI task #{task.inspect}"
    end
  end
  required_local_checks.each do |check|
    unless file_text.include?(check)
      errors << "#{rel_path}: missing required local check #{check.inspect}"
    end
  end
  if file_text.include?("platforms;android-37.2")
    errors << "#{rel_path}: must not reference stale SDK package \"platforms;android-37.2\""
  end
  if file_text.include?("app/lint-baseline.xml")
    errors << "#{rel_path}: must not reference deleted \"app/lint-baseline.xml\""
  end
end

pre_commit_text = File.read(File.join(repo_root, ".githooks", "pre-commit"), encoding: "UTF-8")
pre_commit_uncommented = pre_commit_text.lines.reject { |line| line.lstrip.start_with?("#") }.join
if pre_commit_uncommented.match?(/\bgrep\b[^\n#]*(?:\s-[A-Za-z]*P[A-Za-z]*\b|\s--perl-regexp\b)/)
  errors << ".githooks/pre-commit: must not use non-portable GNU grep -P / --perl-regexp flags"
end

required_verification_tasks = %w[
  :core:compileBenchmarkTestKotlin
  :core:compileLiveTestKotlin
  :app:assembleDebugAndroidTest
]

["AGENTS.md", "docs/AUTO-PUBLISH.md"].each do |rel_path|
  file_text = File.read(File.join(repo_root, rel_path), encoding: "UTF-8")
  unfolded = file_text.gsub(/\\\r?\n/, " ")
  write_cmd_matches = unfolded.scan(/`([^`]*\.\/gradlew\b[^`]*--write-verification-metadata[^`]*)`/).flatten
  if write_cmd_matches.empty?
    write_cmd_matches = unfolded.lines.map(&:strip).select do |line|
      line.match?(/\.\/gradlew\b/) && line.include?("--write-verification-metadata")
    end
  end
  if write_cmd_matches.empty?
    errors << "#{rel_path}: missing local ./gradlew --write-verification-metadata command"
  else
    required_verification_tasks.each do |task|
      task_re = /(?:^|\s)#{Regexp.escape(task)}(?:\s|$)/
      if write_cmd_matches.any? { |cmd| !cmd.match?(task_re) }
        errors << "#{rel_path}: local --write-verification-metadata command must include #{task}"
      end
    end
  end
end

agents_text = File.read(File.join(repo_root, "AGENTS.md"), encoding: "UTF-8")
unless agents_text.match?(/(?:^|\s|`):app:pixel6Api34AtdDebugAndroidTest(?:\s|`|$)/)
  errors << "AGENTS.md: must document local :app:pixel6Api34AtdDebugAndroidTest instrumentation command"
end

auto_publish_text = File.read(File.join(repo_root, "docs", "AUTO-PUBLISH.md"), encoding: "UTF-8")
required_status_check_contexts.each do |ctx|
  unless auto_publish_text.include?(ctx)
    errors << "docs/AUTO-PUBLISH.md: missing required status check #{ctx.inspect} from .github/rulesets/main-protection.json"
  end
end

# 5. Validate .github/workflows/publish.yml gates the build job before exposing signing secrets
#    and keeps release artifact upload/download names deterministic and aligned
publish_path = File.join(repo_root, ".github", "workflows", "publish.yml")
publish_wf = YAML.safe_load(File.read(publish_path, encoding: "UTF-8"), permitted_classes: [Symbol], aliases: true)
publish_triggers = if publish_wf.is_a?(Hash)
                     publish_wf.key?("on") ? publish_wf["on"] : publish_wf[true]
                   end
publish_trigger_names = case publish_triggers
                        when Hash then publish_triggers.keys.map(&:to_s)
                        when Array then publish_triggers.map(&:to_s)
                        when String, Symbol then [publish_triggers.to_s]
                        else []
                        end
unless publish_trigger_names.include?("push")
  stale_publish_push_patterns = [
    /every\s+(?:code\s+)?push\s+to\s+`?main`?/i,
    /code\s+pushes\s+to\s+`?main`?\s+are\s+verified\s+and\s+published/i,
    /push(?:es)?\s+to\s+`?main`?\s+(?:trigger|triggers)\s+`?(?:\.github\/workflows\/)?publish\.yml`?/i
  ]
  ["AGENTS.md", "docs/AUTO-PUBLISH.md", "README.md"].each do |rel_path|
    doc_path = File.join(repo_root, rel_path)
    if !File.exist?(doc_path)
      errors << "#{rel_path}: required documentation file is missing"
      next
    end
    normalized_text = File.read(doc_path, encoding: "UTF-8").gsub(/\s+/, " ")
    if stale_publish_push_patterns.any? { |pat| normalized_text.match?(pat) }
      errors << "#{rel_path}: claims push-triggered publishing to main, but .github/workflows/publish.yml has no push trigger (triggers: #{publish_trigger_names.inspect})"
    end
  end
end
build_job = publish_wf.is_a?(Hash) ? (publish_wf["jobs"] || {})["build"] : nil
release_upload_names = []
if !build_job.is_a?(Hash)
  errors << "publish.yml: missing build job"
else
  raw_needs = build_job["needs"]
  needs_list = case raw_needs
               when Array then raw_needs.map(&:to_s)
               when String then [raw_needs]
               else []
               end
  unless needs_list.include?("verify")
    errors << "publish.yml (job build): must declare needs: [verify] (got #{raw_needs.inspect})"
  end

  build_if = build_job["if"].to_s.strip
  unless build_if == "github.ref == '\''refs/heads/main'\''"
    errors << "publish.yml (job build): must guard with if: github.ref == '\''refs/heads/main'\'' (got #{build_job["if"].inspect})"
  end

  raw_env = build_job["environment"]
  env_name = raw_env.is_a?(Hash) ? raw_env["name"].to_s.strip : raw_env.to_s.strip
  unless env_name == "production-release"
    errors << "publish.yml (job build): must target environment: production-release (got #{raw_env.inspect})"
  end

  build_outputs = build_job["outputs"]
  if build_outputs.is_a?(Hash) && !build_outputs.empty?
    errors << "publish.yml (job build): must not export job outputs (found #{build_outputs.keys.map(&:to_s).sort.inspect}; secret-bearing job outputs risk GitHub Actions masking and must be derived deterministically in jobs.release)"
  elsif !build_outputs.nil? && !build_outputs.is_a?(Hash)
    errors << "publish.yml (job build): must not define outputs (got #{build_outputs.inspect})"
  end

  build_steps = build_job["steps"].is_a?(Array) ? build_job["steps"] : []
  release_upload_steps = build_steps.each_with_index.select do |step, _idx|
    step.is_a?(Hash) &&
      step["uses"].to_s.start_with?("actions/upload-artifact@") &&
      !step["if"].to_s.include?("failure()")
  end
  if release_upload_steps.empty?
    errors << "publish.yml (job build): missing release actions/upload-artifact step"
  else
    release_upload_steps.each do |step, idx|
      step_label = step["name"] || "step ##{idx + 1}"
      with_cfg = step["with"].is_a?(Hash) ? step["with"] : {}
      upload_name = with_cfg["name"].to_s.strip
      if upload_name.empty?
        errors << "publish.yml (job build, #{step_label.inspect}): release actions/upload-artifact must specify a non-empty name"
      else
        release_upload_names << upload_name
        preceding_steps = build_steps[0...idx]
        encoded_in_output = upload_name.scan(/\$\{\{\s*steps\.([A-Za-z0-9_-]+)\.outputs\.([A-Za-z0-9_-]+)\s*\}\}/).any? do |step_id, output_key|
          step_output_encodes_run_attempt.call(preceding_steps, step_id, output_key)
        end
        if upload_name.include?("github.run_attempt") || encoded_in_output
          errors << "publish.yml (job build, #{step_label.inspect}): release actions/upload-artifact name must not include github.run_attempt (got #{upload_name.inspect}); use a run-scoped name with overwrite: true so Re-run failed jobs can download the artifact from attempt 1"
        end
      end

      overwrite = with_cfg["overwrite"]
      unless overwrite == true || overwrite.to_s.strip.downcase == "true"
        errors << "publish.yml (job build, #{step_label.inspect}): release actions/upload-artifact must set overwrite: true so full workflow reruns replace the cross-job artifact cleanly"
      end
    end
  end
end

release_job = publish_wf.is_a?(Hash) ? (publish_wf["jobs"] || {})["release"] : nil
if !release_job.is_a?(Hash)
  errors << "publish.yml: missing release job"
else
  if release_job["if"].to_s.include?("needs.build.outputs.")
    errors << "publish.yml (job release): if must not reference needs.build.outputs. (got #{release_job["if"].inspect})"
  end
  if release_job["env"].is_a?(Hash)
    release_job["env"].each do |env_key, env_val|
      if env_val.to_s.include?("needs.build.outputs.")
        errors << "publish.yml (job release, env.#{env_key}): must not reference needs.build.outputs. (got #{env_val.inspect})"
      end
    end
  end

  release_steps = release_job["steps"].is_a?(Array) ? release_job["steps"] : []
  release_steps.each_with_index do |step, idx|
    next unless step.is_a?(Hash)

    step_label = step["name"] || "step ##{idx + 1}"
    if step["if"].to_s.include?("needs.build.outputs.")
      errors << "publish.yml (job release, #{step_label.inspect}): if must not reference needs.build.outputs. (got #{step["if"].inspect})"
    end
    if step["run"].to_s.include?("needs.build.outputs.")
      errors << "publish.yml (job release, #{step_label.inspect}): run must not reference needs.build.outputs."
    end
    if step["env"].is_a?(Hash)
      step["env"].each do |env_key, env_val|
        if env_val.to_s.include?("needs.build.outputs.")
          errors << "publish.yml (job release, #{step_label.inspect}, env.#{env_key}): must not reference needs.build.outputs. (got #{env_val.inspect})"
        end
      end
    end
    if step["with"].is_a?(Hash)
      step["with"].each do |with_key, with_val|
        if with_val.to_s.include?("needs.build.outputs.")
          errors << "publish.yml (job release, #{step_label.inspect}, with.#{with_key}): must not reference needs.build.outputs. (got #{with_val.inspect})"
        end
      end
    end
  end

  download_steps = release_steps.each_with_index.select do |step, _idx|
    step.is_a?(Hash) && step["uses"].to_s.start_with?("actions/download-artifact@")
  end
  if download_steps.empty?
    errors << "publish.yml (job release): missing actions/download-artifact step"
  else
    download_steps.each do |step, idx|
      step_label = step["name"] || "step ##{idx + 1}"
      with_cfg = step["with"].is_a?(Hash) ? step["with"] : {}
      download_name = with_cfg["name"].to_s.strip
      if download_name.empty?
        errors << "publish.yml (job release, #{step_label.inspect}): actions/download-artifact must specify a non-empty name"
      else
        preceding_steps = release_steps[0...idx]
        encoded_in_output = download_name.scan(/\$\{\{\s*steps\.([A-Za-z0-9_-]+)\.outputs\.([A-Za-z0-9_-]+)\s*\}\}/).any? do |step_id, output_key|
          step_output_encodes_run_attempt.call(preceding_steps, step_id, output_key)
        end
        if download_name.include?("github.run_attempt") || encoded_in_output
          errors << "publish.yml (job release, #{step_label.inspect}): actions/download-artifact name must not include github.run_attempt (got #{download_name.inspect}); use a run-scoped name so Re-run failed jobs can download the artifact from attempt 1"
        end
        if !download_name.include?("needs.build.outputs.") && !release_upload_names.empty? && !release_upload_names.include?(download_name)
          errors << "publish.yml (job release, #{step_label.inspect}): actions/download-artifact name #{download_name.inspect} must match jobs.build release upload name (#{release_upload_names.map(&:inspect).join(", ")})"
        end
      end
    end
  end

  release_cmd_lines = lambda do |script|
    uncommented = script.lines.reject { |line| line.lstrip.start_with?("#") }.join
    unfolded = uncommented.gsub(/\\\r?\n/, " ")
    unfolded.lines.map(&:strip)
  end

  release_create_cmds = []
  release_upload_cmds = []
  release_edit_cmds = []
  release_steps.each do |step|
    next unless step.is_a?(Hash)

    cmds = release_cmd_lines.call(step["run"].to_s)
    release_create_cmds.concat(cmds.select { |cmd| cmd.match?(/\bgh\s+release\s+create\b/) })
    release_upload_cmds.concat(cmds.select { |cmd| cmd.match?(/\bgh\s+release\s+upload\b/) })
    release_edit_cmds.concat(cmds.select { |cmd| cmd.match?(/\bgh\s+release\s+edit\b/) })
  end

  if release_create_cmds.empty?
    errors << "publish.yml (job release): missing gh release create --draft invocation"
  elsif release_create_cmds.any? { |cmd| !cmd.match?(/(?:^|\s)--draft(?:\s|;|&&|\|\||$)/) }
    errors << "publish.yml (job release): every gh release create invocation must pass --draft for atomic draft-then-promote publishing"
  end

  if release_upload_cmds.none? { |cmd| cmd.match?(/(?:^|\s)--clobber(?:\s|;|&&|\|\||$)/) }
    errors << "publish.yml (job release): must upload release assets via gh release upload with --clobber"
  end

  if release_edit_cmds.none? { |cmd| cmd.match?(/(?:^|\s)--draft=false(?:\s|;|&&|\|\||$)/) }
    errors << "publish.yml (job release): must promote draft release via gh release edit --draft=false"
  end
end

# 6. Enforce shared ./.github/actions/setup-android-sdk usage instead of inline sdkmanager/cache steps.
expected_sdk_action_jobs = {
  "refresh-verification-metadata.yml" => ["refresh-verification"],
  "reusable-verify.yml" => ["app-test-and-lint", "app-build", "app-instrumentation"],
  "publish.yml" => ["build"]
}

workflow_paths.each do |wf_path|
  wf_name = File.basename(wf_path)
  wf = YAML.safe_load(File.read(wf_path, encoding: "UTF-8"), permitted_classes: [Symbol], aliases: true)
  next unless wf.is_a?(Hash)

  jobs = wf["jobs"]
  next unless jobs.is_a?(Hash)

  jobs.each do |job_id, job|
    next unless job.is_a?(Hash)

    steps = job["steps"]
    next unless steps.is_a?(Array)

    uses_shared_sdk_action = false
    steps.each_with_index do |step, idx|
      next unless step.is_a?(Hash)

      step_label = step["name"] || "step ##{idx + 1}"
      uses = step["uses"].to_s.strip
      uses_shared_sdk_action = true if uses == "./.github/actions/setup-android-sdk"

      run_script = step["run"].to_s
      if run_script.match?(/\bsdkmanager\b/)
        errors << "#{wf_name} (job #{job_id}, #{step_label.inspect}): inline sdkmanager invocation is forbidden; use ./.github/actions/setup-android-sdk"
      end

      uncommented_run = run_script.lines.reject { |line| line.lstrip.start_with?("#") }.join
      if uncommented_run.match?(/\bapt-get\b/)
        errors << "#{wf_name} (job #{job_id}, #{step_label.inspect}): bare apt-get invocation is forbidden in workflows; use a retried noninteractive helper script (e.g. ./tools/opensim/install_libgdiplus.sh)"
      end

      if uses.start_with?("actions/cache@")
        with_cfg = step["with"].is_a?(Hash) ? step["with"] : {}
        cache_path = with_cfg["path"].to_s
        cache_key = with_cfg["key"].to_s
        if cache_path.match?(/(?:android-sdk|platforms\/android-|build-tools\/)/i) || cache_key.match?(/android-sdk/i)
          errors << "#{wf_name} (job #{job_id}, #{step_label.inspect}): inline Android SDK caching is forbidden; use ./.github/actions/setup-android-sdk"
        end
      end
    end

    if (expected_sdk_action_jobs[wf_name] || []).include?(job_id.to_s) && !uses_shared_sdk_action
      errors << "#{wf_name} (job #{job_id}): must use ./.github/actions/setup-android-sdk"
    end
  end
end

# 7. Ensure refresh-verification-metadata.yml resolves and strictly re-verifies required test/compile tasks.
refresh_wf_path = File.join(repo_root, ".github", "workflows", "refresh-verification-metadata.yml")
refresh_wf = YAML.safe_load(File.read(refresh_wf_path, encoding: "UTF-8"), permitted_classes: [Symbol], aliases: true)
refresh_job = refresh_wf.is_a?(Hash) ? (refresh_wf["jobs"] || {})["refresh-verification"] : nil
if !refresh_job.is_a?(Hash) || !refresh_job["steps"].is_a?(Array)
  errors << "refresh-verification-metadata.yml: missing refresh-verification job steps"
else
  gradlew_invocations = lambda do |script|
    uncommented = script.lines.reject { |line| line.lstrip.start_with?("#") }.join
    unfolded = uncommented.gsub(/\\\r?\n/, " ")
    unfolded.lines.map(&:strip).select { |line| line.match?(/(?:^|&&|\|\||;)\s*\.\/gradlew\b/) }
  end

  write_cmds = []
  strict_cmds = []
  refresh_job["steps"].each do |step|
    next unless step.is_a?(Hash)

    cmds = gradlew_invocations.call(step["run"].to_s)
    write_cmds.concat(cmds.select { |cmd| cmd.include?("--write-verification-metadata") })
    strict_cmds.concat(cmds.select { |cmd| cmd.include?("--dependency-verification=strict") })
  end

  required_verification_tasks.each do |task|
    task_re = /(?:^|\s)#{Regexp.escape(task)}(?:\s|$)/
    if write_cmds.none? { |cmd| cmd.match?(task_re) }
      errors << "refresh-verification-metadata.yml (job refresh-verification): write-verification-metadata step must include #{task}"
    end

    if strict_cmds.none? { |cmd| cmd.match?(task_re) }
      errors << "refresh-verification-metadata.yml (job refresh-verification): strict re-verification step must include #{task}"
    end
  end
end

# 8. Enforce one uniform 40-character commit SHA across all actions/cache* references.
cache_shas = Hash.new { |h, k| h[k] = [] }
action_paths = Dir.glob(File.join(repo_root, ".github", "actions", "*", "action.yml")).sort
(workflow_paths + action_paths).each do |file_path|
  rel_path = file_path.delete_prefix("#{repo_root}/")
  doc = YAML.safe_load(File.read(file_path, encoding: "UTF-8"), permitted_classes: [Symbol], aliases: true)
  next unless doc.is_a?(Hash)

  step_groups = []
  if doc["jobs"].is_a?(Hash)
    doc["jobs"].each do |job_id, job|
      next unless job.is_a?(Hash) && job["steps"].is_a?(Array)

      step_groups << ["job #{job_id}", job["steps"]]
    end
  end
  if doc["runs"].is_a?(Hash) && doc["runs"]["steps"].is_a?(Array)
    step_groups << ["composite", doc["runs"]["steps"]]
  end

  step_groups.each do |group_label, steps|
    steps.each_with_index do |step, idx|
      next unless step.is_a?(Hash)

      uses = step["uses"].to_s.strip
      next unless uses =~ /\Aactions\/cache(?:\/[^@]+)?@(.+)\z/

      sha = Regexp.last_match(1)
      step_label = step["name"] || "step ##{idx + 1}"
      loc = "#{rel_path} (#{group_label}, #{step_label.inspect})"
      if sha =~ /\A[0-9a-f]{40}\z/
        cache_shas[sha] << loc
      else
        errors << "#{loc}: actions/cache reference #{uses.inspect} must pin a 40-character lowercase hex commit SHA"
      end
    end
  end
end

if cache_shas.empty?
  errors << "actions/cache: no actions/cache* references found across .github/workflows/*.yml and .github/actions/*/action.yml"
elsif cache_shas.keys.length > 1
  details = cache_shas.map { |sha, locs| "#{sha} (#{locs.join(", ")})" }.join("; ")
  errors << "actions/cache: all actions/cache* references must pin one uniform commit SHA, found #{cache_shas.keys.length} distinct SHAs: #{details}"
end

# 9. Validate checkReleaseBuilds parity in AGENTS.md, app-build task parity in docs/AUTO-PUBLISH.md,
#    and omit dead lint-results uploads from non-lint build jobs when checkReleaseBuilds is false.
app_gradle_path = File.join(repo_root, "app", "build.gradle.kts")
check_release_builds = nil
if !File.exist?(app_gradle_path)
  errors << "app/build.gradle.kts: required file not found"
else
  app_gradle_text = File.read(app_gradle_path, encoding: "UTF-8")
  lint_block_match = app_gradle_text.match(/\blint\s*\{(.*?)\n\s*\}/m)
  lint_block = lint_block_match ? lint_block_match[1] : ""
  crb_matches = lint_block.scan(/\bcheckReleaseBuilds\s*=\s*(true|false)\b/).flatten
  if crb_matches.length != 1
    errors << "app/build.gradle.kts: expected exactly one checkReleaseBuilds = <true|false> setting in lint { ... } (found #{crb_matches.inspect})"
  else
    check_release_builds = crb_matches.first
    agents_crb_matches = agents_text.scan(/\bcheckReleaseBuilds\s*=\s*(true|false)\b/).flatten.uniq
    unless agents_crb_matches == [check_release_builds]
      errors << "AGENTS.md: must document checkReleaseBuilds = #{check_release_builds} matching app/build.gradle.kts (found #{agents_crb_matches.inspect})"
    end
    if check_release_builds == "false" && agents_text.match?(/\bvital\s+lint\b/i)
      errors << "AGENTS.md: must not claim vital lint runs during :app:assembleRelease when app/build.gradle.kts sets checkReleaseBuilds = false"
    end
  end
end

app_build_job = reusable_jobs["app-build"]
if app_build_job.is_a?(Hash) && app_build_job["steps"].is_a?(Array)
  app_build_tasks = app_build_job["steps"].flat_map do |step|
    next [] unless step.is_a?(Hash)

    run_script = step["run"].to_s
    next [] unless run_script.match?(/\.\/gradlew\b/)

    run_script.scan(/(?:^|\s)(:[A-Za-z0-9_-]+(?::[A-Za-z0-9_-]+)+)(?=\s|$)/).flatten
  end
  app_build_job_name = app_build_job["name"].to_s
  auto_publish_app_build_lines = auto_publish_text.lines.select do |line|
    line.include?("verify / #{app_build_job_name}")
  end
  if auto_publish_app_build_lines.empty?
    errors << "docs/AUTO-PUBLISH.md: missing documentation line for \"verify / #{app_build_job_name}\""
  else
    doc_cmd = auto_publish_app_build_lines.map { |l| l[/`([^`]*\.\/gradlew\b[^`]*)`/, 1] }.compact.first
    if doc_cmd.nil?
      errors << "docs/AUTO-PUBLISH.md: missing ./gradlew command for \"verify / #{app_build_job_name}\""
    else
      doc_tasks = doc_cmd.scan(/(?:^|\s)(:[A-Za-z0-9_-]+(?::[A-Za-z0-9_-]+)+)(?=\s|$)/).flatten
      unless doc_tasks == app_build_tasks
        errors << "docs/AUTO-PUBLISH.md: Gradle tasks for \"verify / #{app_build_job_name}\" (#{doc_tasks.inspect}) must match reusable-verify.yml job app-build (#{app_build_tasks.inspect})"
      end
    end
  end
end

if check_release_builds == "false"
  [
    ["reusable-verify.yml", reusable_jobs],
    ["publish.yml", publish_wf.is_a?(Hash) && publish_wf["jobs"].is_a?(Hash) ? publish_wf["jobs"] : {}]
  ].each do |wf_name, jobs_map|
    jobs_map.each do |job_id, job|
      next unless job.is_a?(Hash) && job["steps"].is_a?(Array)

      runs_lint = job["steps"].any? do |step|
        step.is_a?(Hash) && step["run"].to_s.match?(/(?:^|\s):[A-Za-z0-9_-]+:lint[A-Za-z0-9_-]*(?=\s|$)/)
      end
      next if runs_lint

      job["steps"].each_with_index do |step, idx|
        next unless step.is_a?(Hash)
        next unless step["uses"].to_s.start_with?("actions/upload-artifact@")

        with_cfg = step["with"].is_a?(Hash) ? step["with"] : {}
        upload_path = with_cfg["path"].to_s
        if upload_path.include?("app/build/reports/lint-results-*.*")
          step_label = step["name"] || "step ##{idx + 1}"
          errors << "#{wf_name} (job #{job_id}, #{step_label.inspect}): non-lint build job must not upload app/build/reports/lint-results-*.* when app/build.gradle.kts sets checkReleaseBuilds = false"
        end
      end
    end
  end
end

# 10. Validate .github/workflows/ruleset-drift-check.yml runs live ruleset drift verification on schedule and workflow_dispatch.
drift_wf_path = File.join(repo_root, ".github", "workflows", "ruleset-drift-check.yml")
if !File.exist?(drift_wf_path)
  errors << "ruleset-drift-check.yml: file not found"
else
  drift_wf = YAML.safe_load(File.read(drift_wf_path, encoding: "UTF-8"), permitted_classes: [Symbol], aliases: true)
  if !drift_wf.is_a?(Hash)
    errors << "ruleset-drift-check.yml: workflow YAML must parse to a mapping"
  else
    drift_triggers = drift_wf.key?("on") ? drift_wf["on"] : drift_wf[true]
    drift_trigger_names = case drift_triggers
                          when Hash then drift_triggers.keys.map(&:to_s)
                          when Array then drift_triggers.map(&:to_s)
                          when String, Symbol then [drift_triggers.to_s]
                          else []
                          end
    %w[schedule workflow_dispatch].each do |req_trigger|
      unless drift_trigger_names.include?(req_trigger)
        errors << "ruleset-drift-check.yml: must declare #{req_trigger} trigger"
      end
    end

    drift_run_scripts = (drift_wf["jobs"].is_a?(Hash) ? drift_wf["jobs"].values : []).flat_map do |job|
      next [] unless job.is_a?(Hash) && job["steps"].is_a?(Array)

      job["steps"].map { |step| step.is_a?(Hash) ? step["run"].to_s : "" }
    end.join("\n")

    invokes_verify = drift_run_scripts.lines.any? do |line|
      stripped = line.strip
      next false if stripped.start_with?("#", "echo ")

      stripped.match?(/tools\/ci\/apply_main_ruleset\.sh[^\n]*--verify(?:-effective)?(?:\s|$)/)
    end
    unless invokes_verify
      errors << "ruleset-drift-check.yml: must invoke tools/ci/apply_main_ruleset.sh with --verify"
    end
  end
end

# 11. Validate .github/workflows/ruleset-sync.yml manual gated sync contract.
sync_wf_path = File.join(repo_root, ".github", "workflows", "ruleset-sync.yml")
if !File.exist?(sync_wf_path)
  errors << "ruleset-sync.yml: file not found"
else
  sync_wf = YAML.safe_load(File.read(sync_wf_path, encoding: "UTF-8"), permitted_classes: [Symbol], aliases: true)
  if !sync_wf.is_a?(Hash)
    errors << "ruleset-sync.yml: workflow YAML must parse to a mapping"
  else
    sync_triggers = sync_wf.key?("on") ? sync_wf["on"] : sync_wf[true]
    sync_trigger_names = case sync_triggers
                         when Hash then sync_triggers.keys.map(&:to_s)
                         when Array then sync_triggers.map(&:to_s)
                         when String, Symbol then [sync_triggers.to_s]
                         else []
                         end
    unless sync_trigger_names == ["workflow_dispatch"]
      errors << "ruleset-sync.yml: must declare only workflow_dispatch trigger (got #{sync_trigger_names.inspect})"
    end

    sync_perms = sync_wf["permissions"]
    unless sync_perms == { "contents" => "read" }
      errors << "ruleset-sync.yml: top-level permissions must be {contents: read} (got #{sync_perms.inspect})"
    end

    wd_cfg = sync_triggers.is_a?(Hash) ? sync_triggers["workflow_dispatch"] : nil
    dry_run_input = wd_cfg.is_a?(Hash) && wd_cfg["inputs"].is_a?(Hash) ? wd_cfg["inputs"]["dry_run"] : nil
    if !dry_run_input.is_a?(Hash)
      errors << "ruleset-sync.yml: workflow_dispatch.inputs.dry_run must be defined"
    else
      unless dry_run_input["type"].to_s == "boolean"
        errors << "ruleset-sync.yml: workflow_dispatch.inputs.dry_run.type must be boolean (got #{dry_run_input["type"].inspect})"
      end
      unless dry_run_input["default"] == true
        errors << "ruleset-sync.yml: workflow_dispatch.inputs.dry_run.default must be true (got #{dry_run_input["default"].inspect})"
      end
    end

    sync_jobs = sync_wf["jobs"]
    if !sync_jobs.is_a?(Hash) || sync_jobs.empty?
      errors << "ruleset-sync.yml: must define jobs"
    else
      sync_jobs.each do |job_id, job|
        next unless job.is_a?(Hash)

        job_if = job["if"].to_s.strip
        unless job_if.include?("github.ref == '\''refs/heads/main'\''")
          errors << "ruleset-sync.yml (job #{job_id}): must restrict execution to refs/heads/main via github.ref == '\''refs/heads/main'\'' (got #{job["if"].inspect})"
        end

        job_steps = job["steps"].is_a?(Array) ? job["steps"] : []
        job_steps.each_with_index do |step, idx|
          next unless step.is_a?(Hash)

          uses = step["uses"].to_s.strip
          next if uses.empty? || uses.start_with?("./")

          unless uses =~ /\A[^[:space:]@]+@[0-9a-f]{40}\z/
            step_label = step["name"] || "step ##{idx + 1}"
            errors << "ruleset-sync.yml (job #{job_id}, #{step_label.inspect}): action reference #{uses.inspect} must pin a 40-character lowercase hex commit SHA"
          end
        end
      end

      dry_run_job = sync_jobs["dry-run"]
      if !dry_run_job.is_a?(Hash)
        errors << "ruleset-sync.yml: missing dry-run job"
      else
        dry_env = dry_run_job["environment"]
        unless dry_env.nil?
          errors << "ruleset-sync.yml (job dry-run): must not target an environment (got #{dry_env.inspect})"
        end
        dry_scripts = (dry_run_job["steps"].is_a?(Array) ? dry_run_job["steps"] : []).map { |s| s.is_a?(Hash) ? s["run"].to_s : "" }.join("\n")
        unless dry_scripts.match?(/tools\/ci\/apply_main_ruleset\.sh[^\n]*--dry-run(?:\s|$)/)
          errors << "ruleset-sync.yml (job dry-run): must invoke tools/ci/apply_main_ruleset.sh with --dry-run"
        end
      end

      apply_job = sync_jobs["apply-rulesets"]
      if !apply_job.is_a?(Hash)
        errors << "ruleset-sync.yml: missing apply-rulesets job"
      else
        apply_needs = case apply_job["needs"]
                      when Array then apply_job["needs"].map(&:to_s)
                      when String then [apply_job["needs"]]
                      else []
                      end
        unless apply_needs.include?("dry-run")
          errors << "ruleset-sync.yml (job apply-rulesets): must declare needs: [dry-run] (got #{apply_job["needs"].inspect})"
        end

        apply_if = apply_job["if"].to_s.strip
        unless apply_if.include?("inputs.dry_run == false")
          errors << "ruleset-sync.yml (job apply-rulesets): must guard live apply with inputs.dry_run == false (got #{apply_job["if"].inspect})"
        end

        raw_sync_env = apply_job["environment"]
        sync_env_name = raw_sync_env.is_a?(Hash) ? raw_sync_env["name"].to_s.strip : raw_sync_env.to_s.strip
        unless sync_env_name == "ruleset-admin"
          errors << "ruleset-sync.yml (job apply-rulesets): must target environment: ruleset-admin (got #{raw_sync_env.inspect})"
        end

        apply_steps = apply_job["steps"].is_a?(Array) ? apply_job["steps"] : []
        apply_scripts = apply_steps.map { |s| s.is_a?(Hash) ? s["run"].to_s : "" }.join("\n")
        apply_step_envs = apply_steps.select { |s| s.is_a?(Hash) && s["env"].is_a?(Hash) }.map { |s| s["env"] }

        uses_admin_token = apply_step_envs.any? { |e| e["RULESET_ADMIN_TOKEN"].to_s.strip == "${{ secrets.RULESET_ADMIN_TOKEN }}" }
        unless uses_admin_token
          errors << "ruleset-sync.yml (job apply-rulesets): must pass RULESET_ADMIN_TOKEN from secrets.RULESET_ADMIN_TOKEN without falling back to github.token"
        end

        invokes_apply = apply_scripts.lines.any? do |line|
          stripped = line.strip
          next false if stripped.start_with?("#", "echo ")

          stripped.include?("tools/ci/apply_main_ruleset.sh") &&
            !stripped.include?("--dry-run") &&
            !stripped.include?("--verify")
        end
        unless invokes_apply
          errors << "ruleset-sync.yml (job apply-rulesets): must invoke tools/ci/apply_main_ruleset.sh to apply live rulesets"
        end

        invokes_post_verify = apply_scripts.lines.any? do |line|
          stripped = line.strip
          next false if stripped.start_with?("#", "echo ")

          stripped.match?(/tools\/ci\/apply_main_ruleset\.sh[^\n]*--verify(?:\s|$)/)
        end
        unless invokes_post_verify
          errors << "ruleset-sync.yml (job apply-rulesets): must invoke tools/ci/apply_main_ruleset.sh with --verify after apply"
        end
      end
    end
  end
end

unless errors.empty?
  errors.each { |e| STDERR.puts "check_repo_guardrails error: #{e}" }
  exit 1
end

puts "[check_repo_guardrails] OK: Dependabot risk-tiered groups, main branch ruleset definition, workflow trigger/cache/artifact guardrails, pre-push hook, pre-commit/docs CI parity, publish.yml build gate, shared Android SDK action, verification refresh instrumentation task, and uniform actions/cache SHA pin verified."
' "$REPO_ROOT"

# Verify runtime parity between .github/sensitive-paths.json, tools/ci/audit_open_prs.py, and tools/ci/detect_ci_changes.py.
python3 -c 'import sys
from pathlib import Path

repo_root = Path(sys.argv[1])
sys.path.insert(0, str(repo_root / "tools" / "ci"))

import audit_open_prs
import detect_ci_changes
import sensitive_paths

errors: list[str] = []

for forbidden_attr in ("PROTECTED_PATH_PREFIXES", "PROTECTED_PATH_GLOBS"):
    if hasattr(audit_open_prs, forbidden_attr):
        errors.append(
            f"check_repo_guardrails error: audit_open_prs.py must not define {forbidden_attr}."
        )

policy_file = repo_root / ".github" / "sensitive-paths.json"
policy = sensitive_paths.load_sensitive_path_policy(policy_path=policy_file)


def sample_path_for_pattern(pattern: str) -> str:
    norm = pattern.strip().lstrip("/")
    is_dir = norm.endswith("/")
    segments = [seg for seg in norm.rstrip("/").split("/") if seg]
    out: list[str] = []
    for seg in segments:
        if seg == "**":
            out.append("nested")
        else:
            out.append(seg.replace("*", "Sample").replace("?", "X"))
    if is_dir:
        out.append("SampleFile.kt")
    return "/".join(out)


pattern_count = 0
for category, patterns in policy.items():
    for pattern in patterns:
        pattern_count += 1
        sample = sample_path_for_pattern(pattern)
        if not sensitive_paths.path_matches_pattern(sample, pattern):
            errors.append(
                f"check_repo_guardrails error: sensitive_paths.path_matches_pattern failed for sample {sample!r} (pattern {pattern!r} in {category!r})."
            )
            continue
        if not audit_open_prs.is_protected_path(sample, repo_root=repo_root, policy_path=policy_file):
            errors.append(
                f"check_repo_guardrails error: audit_open_prs.is_protected_path did not exclude {sample!r} for pattern {pattern!r} ({category})."
            )
        classification = detect_ci_changes.classify_sensitive_paths(
            [sample],
            repo_root=str(repo_root),
            policy_path=policy_file,
        )
        if not classification["sensitive"]:
            errors.append(
                f"check_repo_guardrails error: detect_ci_changes.classify_sensitive_paths did not mark {sample!r} sensitive for pattern {pattern!r} ({category})."
            )

if errors:
    for err in errors:
        print(err, file=sys.stderr)
    sys.exit(1)

print(
    f"[check_repo_guardrails] OK: audit_open_prs.py and detect_ci_changes.py enforce all {pattern_count} sensitive-path pattern(s) from .github/sensitive-paths.json."
)
' "$REPO_ROOT"

# Enforce the repository no-R8 build policy across Gradle scripts, *.pro files, and GitHub workflows.
python3 -c 'import os, re, subprocess, sys
from pathlib import Path

repo_root = Path(sys.argv[1])
skip_dirs = {".git", ".gradle", "build", ".idea"}
policy_note = "R8 minification and ProGuard rules are prohibited by the no-R8 build policy (Dec 15, 2026 directive)."

SINGLE_QUOTE = chr(39)


def strip_gradle_comments(source: str) -> str:
    out: list[str] = []
    i = 0
    n = len(source)
    while i < n:
        ch = source[i]
        # Triple-quoted Kotlin/Groovy string literal
        if source.startswith("\"\"\"", i):
            out.append("\"\"\"")
            i += 3
            while i < n:
                if source.startswith("\"\"\"", i):
                    while i + 3 < n and source[i + 3] == "\"":
                        out.append(source[i])
                        i += 1
                    out.append("\"\"\"")
                    i += 3
                    break
                out.append(source[i])
                i += 1
            continue
        # Double-quoted or single-quoted string literal
        if ch == "\"" or ch == SINGLE_QUOTE:
            quote = ch
            out.append(ch)
            i += 1
            while i < n:
                c = source[i]
                out.append(c)
                i += 1
                if c == "\\" and i < n:
                    out.append(source[i])
                    i += 1
                elif c == quote:
                    break
            continue
        # Line comment //
        if ch == "/" and i + 1 < n and source[i + 1] == "/":
            i += 2
            while i < n and source[i] != "\n":
                i += 1
            continue
        # Block comment /* ... */ with Kotlin nesting depth tracking
        if ch == "/" and i + 1 < n and source[i + 1] == "*":
            depth = 1
            i += 2
            out.append(" ")
            while i < n and depth > 0:
                if source[i] == "/" and i + 1 < n and source[i + 1] == "*":
                    depth += 1
                    i += 2
                elif source[i] == "*" and i + 1 < n and source[i + 1] == "/":
                    depth -= 1
                    i += 2
                else:
                    if source[i] == "\n":
                        out.append("\n")
                    i += 1
            continue
        out.append(ch)
        i += 1
    return "".join(out)


gradle_rules = (
    (
        re.compile(r"\b(?:is)?[Mm]inifyEnabled\s*(?:=|\s)\s*true\b|\bsetMinifyEnabled\s*\(\s*true\s*\)"),
        "enables R8 minification (isMinifyEnabled = true)",
    ),
    (
        re.compile(r"\b(?:is)?[Ss]hrinkResources\s*(?:=|\s)\s*true\b|\bsetShrinkResources\s*\(\s*true\s*\)"),
        "enables R8 resource shrinking (isShrinkResources = true)",
    ),
    (
        re.compile(
            r"\b(?:isRemoveUnusedCode|removeUnusedCode|isObfuscate|obfuscate"
            r"|isRemoveUnusedResources|removeUnusedResources|isOptimizeCode|optimizeCode)\s*(?:=|\s)\s*true\b"
            r"|\bset(?:RemoveUnusedCode|Obfuscate|RemoveUnusedResources|OptimizeCode)\s*\(\s*true\s*\)"
        ),
        "enables AGP postprocessing R8 minification/obfuscation",
    ),
    (
        re.compile(r"\b(?:proguardFiles?|consumerProguardFiles?)\b"),
        "declares ProGuard configuration (proguardFiles)",
    ),
    (
        re.compile(r"\btestProguardFiles?\b"),
        "declares test ProGuard configuration (testProguardFile)",
    ),
    (
        re.compile(r"\bgetDefaultProguardFile\s*\("),
        "references default ProGuard rules (getDefaultProguardFile)",
    ),
    (
        re.compile(r"\bminifiedDebug\b"),
        "references prohibited minifiedDebug build type",
    ),
)

workflow_rules = (
    (
        re.compile(r"\baudit_r8_outputs\.py\b"),
        "invokes prohibited R8 audit script (audit_r8_outputs.py)",
    ),
    (
        re.compile(r"\bminifiedDebug\b"),
        "references prohibited minifiedDebug build type",
    ),
    (
        re.compile(r"\bmapping\.txt\b"),
        "references prohibited R8 mapping artifact (mapping.txt)",
    ),
    (
        re.compile(r"\bmapping\.zip\b"),
        "references prohibited R8 mapping archive (mapping.zip)",
    ),
    (
        re.compile(r"\bretrace\b", re.IGNORECASE),
        "references prohibited R8 retrace tooling (retrace)",
    ),
)

gradle_properties_r8_rule = re.compile(r"^android\.enableR8[^\s=:]*")

errors: list[str] = []

# 1. Scan all Gradle scripts (*.gradle and *.gradle.kts) after stripping comments.
gradle_files: list[Path] = []
for dirpath, dirnames, filenames in os.walk(repo_root):
    dirnames[:] = sorted(d for d in dirnames if d not in skip_dirs)
    for name in sorted(filenames):
        if name.endswith(".gradle") or name.endswith(".gradle.kts"):
            gradle_files.append(Path(dirpath) / name)

for gradle_file in sorted(gradle_files, key=lambda p: p.relative_to(repo_root).as_posix()):
    rel = gradle_file.relative_to(repo_root).as_posix()
    raw = gradle_file.read_text(encoding="utf-8")
    stripped = strip_gradle_comments(raw)
    file_matches: list[tuple[int, int, str]] = []
    for rule_idx, (pattern, reason) in enumerate(gradle_rules):
        for match in pattern.finditer(stripped):
            line_no = stripped.count("\n", 0, match.start()) + 1
            file_matches.append((line_no, rule_idx, reason))
    for line_no, _rule_idx, reason in sorted(file_matches):
        errors.append(
            f"check_repo_guardrails error: {rel}:{line_no}: {reason}. {policy_note}"
        )

# 2. Scan gradle.properties files outside skip_dirs for active android.enableR8* properties.
gradle_properties_files: list[Path] = []
for dirpath, dirnames, filenames in os.walk(repo_root):
    dirnames[:] = sorted(d for d in dirnames if d not in skip_dirs)
    for name in sorted(filenames):
        if name == "gradle.properties":
            gradle_properties_files.append(Path(dirpath) / name)

for prop_file in sorted(gradle_properties_files, key=lambda p: p.relative_to(repo_root).as_posix()):
    rel = prop_file.relative_to(repo_root).as_posix()
    for line_no, line in enumerate(prop_file.read_text(encoding="utf-8").splitlines(), start=1):
        stripped_line = line.lstrip()
        if not stripped_line or stripped_line.startswith("#") or stripped_line.startswith("!"):
            continue
        match = gradle_properties_r8_rule.match(stripped_line)
        if match:
            prop_name = match.group(0)
            errors.append(
                f"check_repo_guardrails error: {rel}:{line_no}: configures prohibited R8 Gradle property ({prop_name}). {policy_note}"
            )

# 3. Reject any tracked or working-tree *.pro files across the repository.
pro_files: set[str] = set()
for dirpath, dirnames, filenames in os.walk(repo_root):
    dirnames[:] = sorted(d for d in dirnames if d not in skip_dirs)
    for name in sorted(filenames):
        if name.endswith(".pro"):
            rel = (Path(dirpath) / name).relative_to(repo_root).as_posix()
            pro_files.add(rel)

if (repo_root / ".git").exists():
    proc = subprocess.run(
        ["git", "ls-files", "--", "*.pro"],
        cwd=repo_root,
        capture_output=True,
        text=True,
        check=False,
    )
    if proc.returncode == 0:
        for line in proc.stdout.splitlines():
            line = line.strip()
            if line:
                pro_files.add(line)

for pro_rel in sorted(pro_files):
    errors.append(
        f"check_repo_guardrails error: {pro_rel}: ProGuard rule file is not allowed. {policy_note}"
    )

# 4. Reject R8 audit, mapping, retrace, and minifiedDebug references in GitHub workflows.
workflows_dir = repo_root / ".github" / "workflows"
workflow_files: list[Path] = []
if workflows_dir.is_dir():
    workflow_files = sorted(
        (p for p in workflows_dir.iterdir() if p.is_file() and p.suffix in (".yml", ".yaml")),
        key=lambda p: p.relative_to(repo_root).as_posix(),
    )
    for wf_file in workflow_files:
        rel = wf_file.relative_to(repo_root).as_posix()
        for line_no, line in enumerate(wf_file.read_text(encoding="utf-8").splitlines(), start=1):
            if line.lstrip().startswith("#"):
                continue
            for pattern, reason in workflow_rules:
                if pattern.search(line):
                    errors.append(
                        f"check_repo_guardrails error: {rel}:{line_no}: {reason}. {policy_note}"
                    )

if errors:
    for err in errors:
        print(err, file=sys.stderr)
    sys.exit(1)

print(
    f"[check_repo_guardrails] OK: no-R8 policy verified ({len(gradle_files)} Gradle script(s), "
    f"{len(gradle_properties_files)} gradle.properties file(s), 0 *.pro files, {len(workflow_files)} workflow(s))."
)
' "$REPO_ROOT"
