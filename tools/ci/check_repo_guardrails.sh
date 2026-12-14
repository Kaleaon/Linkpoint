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
#   5. Validates .github/rulesets/main-protection.json schema, enforcement, no admin
#      bypass, strict up-to-date checks, and exact match against CI job names.
#   6. Validates every .github/workflows/*.yml actions/upload-artifact step scopes
#      its artifact name with github.run_attempt (directly or via a step output)
#      or sets overwrite: true so workflow reruns do not fail with HTTP 409.
#   7. Validates .githooks/pre-commit, AGENTS.md, and docs parity against
#      .github/actions/setup-android-sdk/action.yml (SDK package and v2 cache key) and
#      .github/workflows/reusable-verify.yml (key Gradle tasks, unconditional
#      tools/ci/check_repo_guardrails.sh execution in preflight, and
#      needs: [preflight] on every downstream verification job).
#   8. Validates .github/workflows/publish.yml gates the build job behind
#      needs: [verify], if: github.ref == 'refs/heads/main', and
#      environment: production-release so unreviewed branches cannot access
#      production signing secrets.
#   9. Rejects any .github/workflows/*.yml declaring pull_request_target under on.
#  10. Verifies every workflow installing or caching Android SDK packages uses
#      ./.github/actions/setup-android-sdk instead of inline sdkmanager/cache steps.
#  11. Verifies all actions/cache* references across .github/workflows/*.yml and
#      .github/actions/*/action.yml pin one uniform 40-character commit SHA.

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
    "tools/ci/summarize_verification_diff.py"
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
EXPECTED_DIST_SHA256="4f2135b741f272acc88c168a52202a0a63fceee0cd61ee753da79694cd2b1e4b"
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

./tools/ci/check_pinned_actions.sh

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
%w[deletion non_fast_forward pull_request required_status_checks].each do |req_type|
  errors << "main-protection.json: missing required rule #{req_type.inspect}" unless rule_types.include?(req_type)
end

rsc = rules.find { |r| r["type"] == "required_status_checks" }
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
    "verify / Core & MockGrid JVM Tests",
    "verify / Android App Unit Tests & Lint",
    "verify / Android App Debug & Release APKs",
    "verify / Android App Instrumentation & JNI Tests",
    "OpenSim Live Gate"
  ]
  actual_contexts = (params["required_status_checks"] || []).map { |c| c["context"] }
  unless actual_contexts.sort == expected_contexts.sort
    errors << "main-protection.json: required_status_checks must be #{expected_contexts.inspect}, got #{actual_contexts.inspect}"
  end
  actual_contexts.each do |ctx|
    unless workflow_job_names.include?(ctx)
      errors << "main-protection.json: required status check #{ctx.inspect} does not match any job name in ci.yml/reusable-verify.yml/opensim-live.yml"
    end
  end
end

# 3. Validate every .github/workflows/*.yml triggers, Android SDK cache keys, and rerun-safe artifact uploads
expected_sdk_cache_key = "android-sdk-linux-37.0-37.0.0-v2"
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
  :mockgrid:test
  :mockgrid:runOar
  :app:verifyDesignTokensParity
]
required_ci_tasks.each do |task|
  unless ci_run_scripts.include?(task)
    errors << "reusable-verify.yml: expected active CI task #{task.inspect} not found in workflow steps"
  end
end

[".githooks/pre-commit", "AGENTS.md"].each do |rel_path|
  file_text = File.read(File.join(repo_root, rel_path), encoding: "UTF-8")
  required_ci_tasks.each do |task|
    unless file_text.include?(task)
      errors << "#{rel_path}: missing required CI task #{task.inspect}"
    end
  end
  if file_text.include?("platforms;android-37.2")
    errors << "#{rel_path}: must not reference stale SDK package \"platforms;android-37.2\""
  end
  if file_text.include?("app/lint-baseline.xml")
    errors << "#{rel_path}: must not reference deleted \"app/lint-baseline.xml\""
  end
end

# 5. Validate .github/workflows/publish.yml gates the build job before exposing signing secrets
#    and keeps release artifact upload/download names deterministic and aligned
publish_path = File.join(repo_root, ".github", "workflows", "publish.yml")
publish_wf = YAML.safe_load(File.read(publish_path, encoding: "UTF-8"), permitted_classes: [Symbol], aliases: true)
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

  build_outputs = build_job["outputs"].is_a?(Hash) ? build_job["outputs"] : {}
  if build_outputs.key?("artifact_name")
    errors << "publish.yml (job build): must not export artifact_name in outputs (secret-bearing job outputs risk masking; use a deterministic artifact name instead)"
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
      end
    end
  end
end

release_job = publish_wf.is_a?(Hash) ? (publish_wf["jobs"] || {})["release"] : nil
if !release_job.is_a?(Hash)
  errors << "publish.yml: missing release job"
else
  release_steps = release_job["steps"].is_a?(Array) ? release_job["steps"] : []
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
      elsif download_name.include?("needs.build.outputs.")
        errors << "publish.yml (job release, #{step_label.inspect}): actions/download-artifact name must not reference needs.build.outputs. (got #{download_name.inspect})"
      elsif !release_upload_names.empty? && !release_upload_names.include?(download_name)
        errors << "publish.yml (job release, #{step_label.inspect}): actions/download-artifact name #{download_name.inspect} must match jobs.build release upload name (#{release_upload_names.map(&:inspect).join(", ")})"
      end
    end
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

# 7. Ensure refresh-verification-metadata.yml resolves and strictly re-verifies :app:assembleDebugAndroidTest.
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

  if write_cmds.none? { |cmd| cmd.match?(/(?:^|\s):app:assembleDebugAndroidTest(?:\s|$)/) }
    errors << "refresh-verification-metadata.yml (job refresh-verification): write-verification-metadata step must include :app:assembleDebugAndroidTest"
  end

  if strict_cmds.none? { |cmd| cmd.match?(/(?:^|\s):app:assembleDebugAndroidTest(?:\s|$)/) }
    errors << "refresh-verification-metadata.yml (job refresh-verification): strict re-verification step must include :app:assembleDebugAndroidTest"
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

unless errors.empty?
  errors.each { |e| STDERR.puts "check_repo_guardrails error: #{e}" }
  exit 1
end

puts "[check_repo_guardrails] OK: Dependabot risk-tiered groups, main branch ruleset definition, workflow trigger/cache/artifact guardrails, pre-push hook, pre-commit/docs CI parity, publish.yml build gate, shared Android SDK action, verification refresh instrumentation task, and uniform actions/cache SHA pin verified."
' "$REPO_ROOT"
