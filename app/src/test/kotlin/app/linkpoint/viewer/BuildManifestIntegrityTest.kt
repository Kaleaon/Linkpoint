package app.linkpoint.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import java.nio.file.Files
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Build-manifest integrity guard (mirror cycle 450; origin: the macOS
 * pbxproj duplicate-ID defect — a build manifest silently referencing the
 * same ID twice, dropping one file from the build).
 *
 * This is an honest text-level guard, NOT a Gradle/aapt run: it pins the
 * invariants a duplicate/dangling manifest entry would break, reading the
 * same files Gradle and aapt read:
 *  - settings.gradle.kts includes each module once, and every included
 *    module has its build.gradle.kts;
 *  - every libs.* alias referenced from a Gradle script is defined in
 *    gradle/libs.versions.toml, catalog keys are not duplicated, and no
 *    defined alias is left unreferenced;
 *  - AndroidManifest.xml declares no permission, feature, or component
 *    twice; every ".Component" it names exists as a source file; every
 *    @type/name resource it references resolves in res/;
 *  - no Gradle script excludes sources from a source set (the one
 *    packaging resources.excludes is not a source exclusion), and every
 *    .kt/.java file in the repo lives under a src/<set>/ tree where a
 *    source set compiles it — nothing on disk is silently uncompiled;
 *  - files the build scripts name directly (lint baseline, git hook,
 *    MockGrid entry points) exist, and no debug.keystore
 *    is committed to the repo;
 *  - version/release metadata has one canonical source (cycle 452):
 *    publish.yml stamps versionName 2.0.<run-102>, versionCode
 *    1000 + <run>, tag v2.0.0.<run> without pushing README commits to
 *    main; README.md links permanently to /releases/latest; local-build
 *    defaults and the ViewerIdentity fallback agree and pin no release number;
 *  - no-R8 build policy (Dec 15, 2026 directive): no Gradle script enables
 *    R8 minification/resource shrinking/postprocessing or declares ProGuard
 *    files/getDefaultProguardFile, no gradle.properties sets android.enableR8*,
 *    no *.pro files exist in the repository, and no workflow references
 *    audit_r8_outputs.py, minifiedDebug, mapping.txt, mapping.zip, or retrace.
 */
class BuildManifestIntegrityTest {
    private fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").isFile &&
                File(dir, "gradle/libs.versions.toml").isFile
            ) {
                return dir
            }
            dir = dir.parentFile
        }
        error("repo root (settings.gradle.kts + gradle/libs.versions.toml) not found above user.dir")
    }

    private fun gradleScripts(root: File): List<File> = listOf(
        "settings.gradle.kts",
        "build.gradle.kts",
        "app/build.gradle.kts",
        "core/build.gradle.kts",
        "mockgrid/build.gradle.kts",
    ).map { File(root, it) }

    @Test
    fun settingsIncludesEachModuleOnceAndEveryModuleHasABuildScript() {
        val root = repoRoot()
        val settings = File(root, "settings.gradle.kts").readText()
        val included =
            Regex("""include\(([^)]*)\)""")
                .findAll(settings)
                .flatMap { Regex(""""(:[\w-]+)"""").findAll(it.groupValues[1]).map { m -> m.groupValues[1] } }
                .toList()
        assertTrue("settings must include modules", included.isNotEmpty())
        assertEquals("duplicate module include", included.size, included.toSet().size)
        for (module in included) {
            val dir = File(root, module.removePrefix(":"))
            assertTrue("$module directory missing", dir.isDirectory)
            assertTrue("$module/build.gradle.kts missing", File(dir, "build.gradle.kts").isFile)
        }
    }

    @Test
    fun everyCatalogAliasReferencedIsDefinedAndKeysAreNotDuplicated() {
        val root = repoRoot()
        val catalog = File(root, "gradle/libs.versions.toml").readLines()
        val defined = mutableSetOf<String>()
        var section = ""
        for (raw in catalog) {
            val line = raw.trim()
            val header = Regex("""\[(\w+)]""").matchEntire(line)
            if (header != null) {
                section = header.groupValues[1]
                continue
            }
            if (line.isEmpty() || line.startsWith("#") || "=" !in line) continue
            val key = line.substringBefore("=").trim()
            val alias =
                when (section) {
                    "libraries" -> key.replace("-", ".")
                    "plugins" -> "plugins." + key.replace("-", ".")
                    "versions" -> "versions." + key.replace("-", ".")
                    else -> continue
                }
            assertTrue("duplicate catalog key $section.$key", defined.add(alias))
        }
        val referenced =
            gradleScripts(root)
                .flatMap {
                    Regex("""libs\.([a-zA-Z0-9_.]+)""")
                        .findAll(it.readText())
                        .map { m -> m.groupValues[1].removeSuffix(".get") }
                }.toSet()
        assertEquals(
            "libs.* references with no catalog definition",
            emptySet<String>(),
            referenced - defined,
        )
        assertEquals(
            "defined-but-unused catalog aliases",
            emptySet<String>(),
            defined.filterNot { it.startsWith("versions.") }.toSet() - referenced,
        )
    }

    @Test
    fun manifestDeclaresNothingTwiceAndEveryReferenceResolves() {
        val root = repoRoot()
        val manifest = File(root, "app/src/main/AndroidManifest.xml").readText()
        for (tag in listOf("uses-permission", "uses-feature", "activity", "service", "provider")) {
            val names =
                Regex("""<$tag[^>]*android:name="([^"]+)"""")
                    .findAll(manifest)
                    .map { it.groupValues[1] }
                    .toList()
            assertEquals("duplicate <$tag> declaration", names.size, names.toSet().size)
            if (tag in listOf("activity", "service")) {
                for (name in names.filter { it.startsWith(".") }) {
                    val source =
                        File(
                            root,
                            "app/src/main/kotlin/app/linkpoint/viewer/${name.removePrefix(".")}.kt",
                        )
                    assertTrue("manifest component $name has no source file", source.isFile)
                }
            }
        }
        // Resource definitions: file-based (res/<type>*/<name>.*) and
        // value-based (<string|color|style|plurals name="..."> in values*).
        val resDir = File(root, "app/src/main/res")
        val definedRes = mutableSetOf<String>()
        resDir.walkTopDown().filter { it.isFile }.forEach { file ->
            val type = file.parentFile?.name?.substringBefore("-") ?: ""
            if (type == "values") {
                Regex("""<(?:string|color|style|plurals|dimen|bool|integer)\s+name="([^"]+)"""")
                    .findAll(file.readText())
                    .forEach { definedRes += "$type/${it.groupValues[1]}" }
                // Values resources are referenced by their element type, not
                // by "values"; record those forms too.
                Regex("""<(string|color|style|plurals|dimen|bool|integer)\s+name="([^"]+)"""")
                    .findAll(file.readText())
                    .forEach { definedRes += "${it.groupValues[1]}/${it.groupValues[2]}" }
            } else {
                definedRes += "$type/${file.name.substringBefore(".")}"
            }
        }
        val referencedRes =
            Regex("""@(\w+)/([\w.]+)""")
                .findAll(manifest)
                .map { "${it.groupValues[1]}/${it.groupValues[2]}" }
                .toSet()
        assertTrue("manifest must reference resources", referencedRes.isNotEmpty())
        assertEquals(
            "manifest resource references that do not resolve in res/",
            emptySet<String>(),
            referencedRes - definedRes,
        )
    }

    @Test
    fun manifestDeclaresLegacyBluetoothPermissionForApi30AndBelow() {
        val root = repoRoot()
        val document =
            DocumentBuilderFactory
                .newInstance()
                .newDocumentBuilder()
                .parse(File(root, "app/src/main/AndroidManifest.xml"))
        val nodes = document.getElementsByTagName("uses-permission")
        val bluetoothPermissions =
            (0 until nodes.length)
                .mapNotNull { nodes.item(it) as? Element }
                .filter { it.getAttribute("android:name") == "android.permission.BLUETOOTH" }
        assertEquals(
            "AndroidManifest.xml must declare android.permission.BLUETOOTH exactly once",
            1,
            bluetoothPermissions.size,
        )
        assertEquals(
            "android.permission.BLUETOOTH must be capped to API 30 via android:maxSdkVersion=\"30\"",
            "30",
            bluetoothPermissions.single().getAttribute("android:maxSdkVersion"),
        )
    }

    @Test
    fun noSourceSetExcludesAndEverySourceFileIsInACompiledTree() {
        val root = repoRoot()
        for (script in gradleScripts(root)) {
            val text = script.readText()
            // packaging { resources.excludes } drops META-INF licence files
            // from the APK, and test.exclude("**/*BenchmarkTest.class") filters
            // opt-in microbenchmarks out of default unit tests without excluding
            // any source files from compilation.
            val withoutNonSourceExcludes =
                text
                    .replace(Regex("""resources\.excludes[^\n]*"""), "")
                    .replace(Regex("""test\.exclude\([^\n]*\)"""), "")
            assertTrue(
                "${script.name} must not exclude sources",
                !withoutNonSourceExcludes.contains(".exclude") &&
                    !withoutNonSourceExcludes.contains("exclude(") &&
                    !withoutNonSourceExcludes.contains("setExcludes"),
            )
        }
        val skipDirs = setOf(".git", "build", ".gradle")
        val stray = mutableListOf<String>()
        val seenInSourceSet = mutableSetOf<String>()
        root
            .walkTopDown()
            .onEnter { it.name !in skipDirs }
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .forEach { file ->
                val rel = file.relativeTo(root).path.replace(File.separatorChar, '/')
                val inSourceSet =
                    Regex("""^[\w-]+/src/(main|test|testFixtures|androidTest|benchmarkTest)/(kotlin|java)/""")
                        .containsMatchIn(rel) ||
                        Regex("""^core/src/liveTest/(kotlin|java)/""")
                            .containsMatchIn(rel)
                if (!inSourceSet) {
                    stray += rel
                } else {
                    // Same package + same file name twice in one source set
                    // is the duplicate-ID shape: one of them shadows the
                    // other. Same name in different packages/modules is fine.
                    val pkg =
                        Regex("""(?m)^package\s+([\w.]+)""")
                            .find(file.readText())
                            ?.groupValues
                            ?.get(1) ?: ""
                    val sourceSet = rel.substringBefore("/kotlin/").substringBefore("/java/")
                    val key = "$sourceSet|$pkg|${file.name}"
                    assertTrue("duplicate source $key", seenInSourceSet.add(key))
                }
            }
        assertEquals("source files outside any compiled source set", emptyList<String>(), stray)
    }

    @Test
    fun versionMetadataHasOneCanonicalSource() {
        val root = repoRoot()
        // Canonical source: the publish workflow's run-number formula.
        // Changing any leg of it must update the others (and this guard)
        // deliberately — the in-app updater parses the run back out of
        // the tag / versionCode (see UpdateInfo.installedRun).
        val publish = File(root, ".github/workflows/publish.yml").readText()
        assertTrue(
            "publish.yml versionCode formula changed",
            publish.contains("CODE=\$((1000 + RUN_NUMBER))"),
        )
        assertTrue(
            "publish.yml versionName formula changed",
            publish.contains("NAME=\"2.0.\$((RUN_NUMBER - 102))\""),
        )
        assertTrue(
            "publish.yml release tag formula changed",
            publish.contains("RELEASE_TAG: v2.0.0.\${{ github.run_number }}"),
        )
        assertTrue(
            "publish.yml must not push README commits directly to main",
            !publish.contains("update-readme") && !publish.contains("git push origin main"),
        )
        // defaultConfig keeps static local defaults (run 0) so BuildConfig
        // stays cacheable; release builds inject per-run Gradle properties
        // lazily through androidComponents variant outputs.
        val appBuild = File(root, "app/build.gradle.kts").readText()
        assertTrue(
            "app defaultConfig versionCode default changed",
            appBuild.contains("versionCode = 1"),
        )
        assertTrue(
            "app defaultConfig versionName default changed",
            appBuild.contains("versionName = \"2.0.0\""),
        )
        assertTrue(
            "app releaseVersionCode lazy property wiring missing",
            appBuild.contains("providers.gradleProperty(\"linkpointVersionCode\")"),
        )
        assertTrue(
            "app releaseVersionName lazy property wiring missing",
            appBuild.contains("providers.gradleProperty(\"linkpointVersionName\")"),
        )
        assertTrue(
            "app androidComponents release manifest stamping missing",
            appBuild.contains("androidComponents") && appBuild.contains("SingleArtifact.MERGED_MANIFEST"),
        )
        // README uses the live release badge and permanent /releases/latest
        // links rather than a bot-rewritten static release pin.
        val readme = File(root, "README.md").readText()
        assertTrue(
            "README must not contain bot-rewritten LATEST-RELEASE markers",
            !readme.contains("<!-- LATEST-RELEASE:START -->") && !readme.contains("<!-- LATEST-RELEASE:END -->"),
        )
        assertTrue(
            "README must link to /releases/latest",
            readme.contains("https://github.com/Kaleaon/Linkpoint-Android/releases/latest"),
        )
        assertTrue(
            "README must not pin a static release tag",
            !Regex(
                """https://github\.com/Kaleaon/Linkpoint-Android/releases/tag/v2\.0\.0\.\d+""",
            ).containsMatchIn(readme),
        )
        // No other static file pins a release number: the identity
        // fallback and the Stitch loop manifest carry the local-build
        // defaults, so they cannot go stale on the next publish (the
        // pre-452 2.0.0.27 / 1027 pins did, and screens displayed them).
        val identity =
            File(
                root,
                "core/src/main/kotlin/app/linkpoint/core/ViewerIdentity.kt",
            ).readText()
        assertTrue("ViewerIdentity fallback version changed", identity.contains("const val VERSION = BASE_VERSION"))
        assertTrue("ViewerIdentity fallback run changed", identity.contains("const val BUILD_RUN = 0"))
        assertTrue("ViewerIdentity fallback code changed", identity.contains("const val VERSION_CODE = 1"))
        assertTrue(
            "ViewerIdentity must not pin a release number",
            !Regex("""const val \w+ = "2\.0\.0\.\d""").containsMatchIn(identity),
        )
        val loopJson = File(root, ".stitch/loop.json").readText()
        assertTrue("loop.json must reference Stitch Loop URL", loopJson.contains("https://stitch.google.com/loop/"))
        assertTrue("loop.json versionName must be the local default", loopJson.contains("\"versionName\": \"2.0.0\""))
        assertTrue("loop.json versionCode must be the local default", loopJson.contains("\"versionCode\": 1"))
        assertTrue("loop.json must reference Kaleaon/Linkpoint-Android", loopJson.contains("Kaleaon/Linkpoint-Android"))
        // Release metadata lives on GitHub Releases (the updater reads
        // releases/latest); there is no update.json to keep in sync.
        assertTrue("unexpected update.json at repo root", !File(root, "update.json").exists())
    }

    @Test
    fun filesNamedDirectlyByBuildScriptsExist() {
        val root = repoRoot()
        for (rel in listOf(
            ".githooks/pre-commit",
            ".githooks/pre-push",
            "mockgrid/src/main/kotlin/MockGridMain.kt",
            "mockgrid/src/main/kotlin/OarBuilderMain.kt",
        )) {
            assertTrue("$rel named by a build script but missing", File(root, rel).isFile)
        }
        val debugKeystoreTracked = File(root, ".git").exists() && runCatching {
            val process = ProcessBuilder("git", "ls-files", "--error-unmatch", "debug.keystore")
                .directory(root)
                .redirectErrorStream(true)
                .start()
            process.waitFor() == 0
        }.getOrDefault(false)
        assertTrue(
            "debug.keystore must not be committed to the repository",
            !debugKeystoreTracked,
        )
        val gitignore = File(root, ".gitignore").readText()
        assertTrue(
            ".gitignore must ignore *.keystore without a !debug.keystore exception",
            gitignore.lines().any { it.trim() == "*.keystore" } &&
                gitignore.lines().none { it.trim() == "!debug.keystore" },
        )
    }

    private fun stripGradleComments(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        val n = source.length
        while (i < n) {
            val ch = source[i]
            // Triple-quoted Kotlin/Groovy string literal
            if (source.startsWith("\"\"\"", i)) {
                out.append("\"\"\"")
                i += 3
                while (i < n) {
                    if (source.startsWith("\"\"\"", i)) {
                        while (i + 3 < n && source[i + 3] == '"') {
                            out.append(source[i])
                            i++
                        }
                        out.append("\"\"\"")
                        i += 3
                        break
                    }
                    out.append(source[i])
                    i++
                }
                continue
            }
            // Double-quoted or single-quoted string literal
            if (ch == '"' || ch == '\'') {
                val quote = ch
                out.append(ch)
                i++
                while (i < n) {
                    val c = source[i]
                    out.append(c)
                    i++
                    if (c == '\\' && i < n) {
                        out.append(source[i])
                        i++
                    } else if (c == quote) {
                        break
                    }
                }
                continue
            }
            // Line comment //
            if (ch == '/' && i + 1 < n && source[i + 1] == '/') {
                i += 2
                while (i < n && source[i] != '\n') {
                    i++
                }
                continue
            }
            // Block comment /* ... */ with Kotlin nesting depth tracking
            if (ch == '/' && i + 1 < n && source[i + 1] == '*') {
                var depth = 1
                i += 2
                out.append(' ')
                while (i < n && depth > 0) {
                    if (source[i] == '/' && i + 1 < n && source[i + 1] == '*') {
                        depth++
                        i += 2
                    } else if (source[i] == '*' && i + 1 < n && source[i + 1] == '/') {
                        depth--
                        i += 2
                    } else {
                        if (source[i] == '\n') {
                            out.append('\n')
                        }
                        i++
                    }
                }
                continue
            }
            out.append(ch)
            i++
        }
        return out.toString()
    }

    private fun lineNumberAt(text: String, offset: Int): Int {
        var line = 1
        val limit = offset.coerceAtMost(text.length)
        for (i in 0 until limit) {
            if (text[i] == '\n') {
                line++
            }
        }
        return line
    }

    private fun noR8GradleRules(): List<Pair<Regex, String>> = listOf(
        Regex("""\b(?:is)?[Mm]inifyEnabled\s*(?:=|\s)\s*true\b|\bsetMinifyEnabled\s*\(\s*true\s*\)""") to
            "enables R8 minification (isMinifyEnabled = true)",
        Regex("""\b(?:is)?[Ss]hrinkResources\s*(?:=|\s)\s*true\b|\bsetShrinkResources\s*\(\s*true\s*\)""") to
            "enables R8 resource shrinking (isShrinkResources = true)",
        Regex(
            """\b(?:isRemoveUnusedCode|removeUnusedCode|isObfuscate|obfuscate|isRemoveUnusedResources|removeUnusedResources|isOptimizeCode|optimizeCode)\s*(?:=|\s)\s*true\b|\bset(?:RemoveUnusedCode|Obfuscate|RemoveUnusedResources|OptimizeCode)\s*\(\s*true\s*\)""",
        ) to
            "enables AGP postprocessing R8 minification/obfuscation",
        Regex("""\b(?:proguardFiles?|consumerProguardFiles?)\b""") to
            "declares ProGuard configuration (proguardFiles)",
        Regex("""\btestProguardFiles?\b""") to
            "declares test ProGuard configuration (testProguardFile)",
        Regex("""\bgetDefaultProguardFile\s*\(""") to
            "references default ProGuard rules (getDefaultProguardFile)",
        Regex("""\bminifiedDebug\b""") to
            "references prohibited minifiedDebug build type",
    )

    private fun noR8WorkflowRules(): List<Pair<Regex, String>> = listOf(
        Regex("""\baudit_r8_outputs\.py\b""") to
            "invokes prohibited R8 audit script (audit_r8_outputs.py)",
        Regex("""\bminifiedDebug\b""") to
            "references prohibited minifiedDebug build type",
        Regex("""\bmapping\.txt\b""") to
            "references prohibited R8 mapping artifact (mapping.txt)",
        Regex("""\bmapping\.zip\b""") to
            "references prohibited R8 mapping archive (mapping.zip)",
        Regex("""\bretrace\b""", RegexOption.IGNORE_CASE) to
            "references prohibited R8 retrace tooling (retrace)",
    )

    private fun findWorkflowNoR8Violations(
        rel: String,
        raw: String,
        policyNote: String,
    ): List<String> {
        val workflowRules = noR8WorkflowRules()
        val violations = mutableListOf<String>()
        raw.lines().forEachIndexed { idx, line ->
            if (!line.trimStart().startsWith("#")) {
                for ((pattern, reason) in workflowRules) {
                    if (pattern.find(line) != null) {
                        violations += "$rel:${idx + 1}: $reason. $policyNote"
                    }
                }
            }
        }
        return violations
    }

    private fun findGradlePropertiesNoR8Violations(
        rel: String,
        raw: String,
        policyNote: String,
    ): List<String> {
        val r8PropertyPattern = Regex("""^android\.enableR8[^\s=:]*""")
        val violations = mutableListOf<String>()
        raw.lines().forEachIndexed { idx, line ->
            val trimmed = line.trimStart()
            if (trimmed.isNotEmpty() && !trimmed.startsWith("#") && !trimmed.startsWith("!")) {
                val match = r8PropertyPattern.find(trimmed)
                if (match != null) {
                    violations +=
                        "$rel:${idx + 1}: configures prohibited R8 Gradle property (${match.value}). $policyNote"
                }
            }
        }
        return violations
    }

    private fun findGradleNoR8Violations(
        rel: String,
        raw: String,
        policyNote: String,
    ): List<String> {
        val stripped = stripGradleComments(raw)
        val fileMatches = mutableListOf<Triple<Int, Int, String>>()
        noR8GradleRules().forEachIndexed { ruleIdx, (pattern, reason) ->
            var match = pattern.find(stripped)
            while (match != null) {
                val lineNo = lineNumberAt(stripped, match.range.first)
                fileMatches += Triple(lineNo, ruleIdx, reason)
                match = match.next()
            }
        }
        fileMatches.sortWith(compareBy<Triple<Int, Int, String>>({ it.first }, { it.second }))
        return fileMatches.map { (lineNo, _, reason) -> "$rel:$lineNo: $reason. $policyNote" }
    }

    private fun findProFileViolations(
        root: File,
        skipDirs: Set<String>,
        policyNote: String,
    ): List<String> {
        val proFiles = linkedSetOf<String>()
        root
            .walkTopDown()
            .onEnter { it.name !in skipDirs }
            .filter { it.isFile && it.extension == "pro" }
            .forEach { file ->
                proFiles += file.relativeTo(root).path.replace(File.separatorChar, '/')
            }
        if (File(root, ".git").exists()) {
            val trackedProFiles =
                runCatching {
                    val process =
                        ProcessBuilder("git", "ls-files", "--", "*.pro")
                            .directory(root)
                            .redirectErrorStream(false)
                            .start()
                    val out = String(process.inputStream.readAllBytes(), Charsets.UTF_8)
                    if (process.waitFor() == 0) {
                        out.lines().map { it.trim() }.filter { it.isNotEmpty() }
                    } else {
                        emptyList()
                    }
                }.getOrDefault(emptyList())
            proFiles += trackedProFiles
        }
        return proFiles.sorted().map { proRel ->
            "$proRel: ProGuard rule file is not allowed. $policyNote"
        }
    }

    @Test
    fun noR8MinificationOrProguardRulesConfigured() {
        val root = repoRoot()
        val skipDirs = setOf(".git", "build", ".gradle", ".idea")
        val policyNote =
            "R8 minification and ProGuard rules are prohibited by the no-R8 build policy (Dec 15, 2026 directive)."
        val violations = mutableListOf<String>()

        val allGradleScripts =
            root
                .walkTopDown()
                .onEnter { it.name !in skipDirs }
                .filter { it.isFile && (it.name.endsWith(".gradle") || it.name.endsWith(".gradle.kts")) }
                .sortedBy { it.relativeTo(root).path.replace(File.separatorChar, '/') }
                .toList()
        assertTrue("Expected Gradle scripts to scan for no-R8 policy", allGradleScripts.isNotEmpty())

        for (script in allGradleScripts) {
            val rel = script.relativeTo(root).path.replace(File.separatorChar, '/')
            violations += findGradleNoR8Violations(rel, Files.readString(script.toPath()), policyNote)
        }

        val allGradleProperties =
            root
                .walkTopDown()
                .onEnter { it.name !in skipDirs }
                .filter { it.isFile && it.name == "gradle.properties" }
                .sortedBy { it.relativeTo(root).path.replace(File.separatorChar, '/') }
                .toList()
        assertTrue("Expected gradle.properties to scan for no-R8 policy", allGradleProperties.isNotEmpty())

        for (propFile in allGradleProperties) {
            val rel = propFile.relativeTo(root).path.replace(File.separatorChar, '/')
            violations += findGradlePropertiesNoR8Violations(rel, Files.readString(propFile.toPath()), policyNote)
        }

        violations += findProFileViolations(root, skipDirs, policyNote)

        val workflowsDir = File(root, ".github/workflows")
        if (workflowsDir.isDirectory) {
            workflowsDir
                .listFiles { f -> f.isFile && (f.name.endsWith(".yml") || f.name.endsWith(".yaml")) }
                ?.sortedBy { it.name }
                ?.forEach { wf ->
                    val rel = wf.relativeTo(root).path.replace(File.separatorChar, '/')
                    violations += findWorkflowNoR8Violations(rel, Files.readString(wf.toPath()), policyNote)
                }
        }

        assertEquals(
            "No-R8 policy violations detected:\n${violations.joinToString("\n")}",
            emptyList<String>(),
            violations,
        )
    }

    @Test
    fun noR8ScannerCatchesMultilineAssignmentsAndConsumerProguardFiles() {
        val policyNote = "policy"
        val script =
            """
            android {
                buildTypes {
                    release {
                        isMinifyEnabled =
                            /* comment spanning line */
                            true
                        isShrinkResources
                            = true
                        setMinifyEnabled(
                            true
                        )
                        consumerProguardFiles("consumer-rules.txt")
                        consumerProguardFile("consumer-single.txt")
                    }
                }
            }
            """.trimIndent()

        val violations = findGradleNoR8Violations("app/build.gradle.kts", script, policyNote)
        assertEquals(
            listOf(
                "app/build.gradle.kts:4: enables R8 minification (isMinifyEnabled = true). $policyNote",
                "app/build.gradle.kts:7: enables R8 resource shrinking (isShrinkResources = true). $policyNote",
                "app/build.gradle.kts:9: enables R8 minification (isMinifyEnabled = true). $policyNote",
                "app/build.gradle.kts:12: declares ProGuard configuration (proguardFiles). $policyNote",
                "app/build.gradle.kts:13: declares ProGuard configuration (proguardFiles). $policyNote",
            ),
            violations,
        )
    }

    @Test
    fun noR8CommentStripperHandlesNestedCommentsStringsAndUnclosedBlocks() {
        val policyNote = "policy"
        val nestedOnly =
            """
            /* outer comment
               /* nested comment */
               still inside outer comment:
               isMinifyEnabled = true
               consumerProguardFiles("rules.txt")
            */
            val ok = "/* not a comment // also not */"
            val escaped = "escaped \" /* still string"
            val raw = ${"\"\"\""}
                /* inside triple-quoted string */
                // still inside triple-quoted string
            ${"\"\"\""}
            """.trimIndent()
        assertEquals(emptyList<String>(), findGradleNoR8Violations("app/build.gradle.kts", nestedOnly, policyNote))

        val afterStringsAndUnclosed =
            """
            val s1 = "escaped \" /* not a comment"
            val s2 = ${"\"\"\""}/* not a comment ${"\"\"\""}
            isMinifyEnabled = true
            /* unclosed comment with isShrinkResources = true
            """.trimIndent()
        assertEquals(
            listOf("app/build.gradle.kts:3: enables R8 minification (isMinifyEnabled = true). $policyNote"),
            findGradleNoR8Violations("app/build.gradle.kts", afterStringsAndUnclosed, policyNote),
        )
    }

    @Test
    fun noR8ProFileDiscoveryDetectsGitignoredProFiles() {
        val tempRoot = Files.createTempDirectory("linkpoint-no-r8-pro-test").toFile()
        try {
            val initProc =
                ProcessBuilder("git", "init")
                    .directory(tempRoot)
                    .redirectErrorStream(true)
                    .start()
            assertEquals(0, initProc.waitFor())

            Files.writeString(File(tempRoot, ".gitignore").toPath(), "*.pro\n")
            val ignoredPro = File(tempRoot, "app/local-ignored.pro")
            assertTrue(ignoredPro.parentFile?.mkdirs() == true)
            Files.writeString(ignoredPro.toPath(), "-keep class app.linkpoint.** { *; }\n")

            val violations =
                findProFileViolations(
                    tempRoot,
                    skipDirs = setOf(".git", "build", ".gradle", ".idea"),
                    policyNote = "policy",
                )
            assertEquals(
                listOf("app/local-ignored.pro: ProGuard rule file is not allowed. policy"),
                violations,
            )
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun noR8ScannerCatchesPostprocessingFlagsAndGetDefaultProguardFile() {
        val policyNote = "policy"
        val positiveScript =
            """
            android {
                buildTypes {
                    release {
                        postprocessing {
                            isRemoveUnusedCode = true
                            isObfuscate =
                                true
                            isRemoveUnusedResources
                                = true
                            isOptimizeCode = /* comment */ true
                            removeUnusedCode true
                            obfuscate true
                            removeUnusedResources true
                            optimizeCode true
                            setObfuscate(true)
                        }
                        val defaultRules = getDefaultProguardFile("proguard-android-optimize.txt")
                        val multilineRules = getDefaultProguardFile(
                            "proguard-android.txt"
                        )
                    }
                }
            }
            """.trimIndent()

        val violations = findGradleNoR8Violations("app/build.gradle.kts", positiveScript, policyNote)
        assertEquals(
            listOf(
                "app/build.gradle.kts:5: enables AGP postprocessing R8 minification/obfuscation. $policyNote",
                "app/build.gradle.kts:6: enables AGP postprocessing R8 minification/obfuscation. $policyNote",
                "app/build.gradle.kts:8: enables AGP postprocessing R8 minification/obfuscation. $policyNote",
                "app/build.gradle.kts:10: enables AGP postprocessing R8 minification/obfuscation. $policyNote",
                "app/build.gradle.kts:11: enables AGP postprocessing R8 minification/obfuscation. $policyNote",
                "app/build.gradle.kts:12: enables AGP postprocessing R8 minification/obfuscation. $policyNote",
                "app/build.gradle.kts:13: enables AGP postprocessing R8 minification/obfuscation. $policyNote",
                "app/build.gradle.kts:14: enables AGP postprocessing R8 minification/obfuscation. $policyNote",
                "app/build.gradle.kts:15: enables AGP postprocessing R8 minification/obfuscation. $policyNote",
                "app/build.gradle.kts:17: references default ProGuard rules (getDefaultProguardFile). $policyNote",
                "app/build.gradle.kts:18: references default ProGuard rules (getDefaultProguardFile). $policyNote",
            ),
            violations,
        )

        val negativeScript =
            """
            android {
                buildTypes {
                    release {
                        postprocessing {
                            isRemoveUnusedCode = false
                            isObfuscate = false
                            isRemoveUnusedResources = false
                            isOptimizeCode = false
                            removeUnusedCode false
                            obfuscate false
                            removeUnusedResources false
                            optimizeCode false
                            setObfuscate(false)
                        }
                        // Never call getDefaultProguardFile("proguard-android-optimize.txt")
                        /* isObfuscate = true; removeUnusedCode = true; getDefaultProguardFile("x.txt") */
                    }
                }
            }
            """.trimIndent()
        assertEquals(
            emptyList<String>(),
            findGradleNoR8Violations("app/build.gradle.kts", negativeScript, policyNote),
        )
    }

    @Test
    fun noR8WorkflowScannerCatchesMappingAndRetraceReferences() {
        val policyNote = "policy"
        val positiveWorkflow =
            """
            jobs:
              release:
                steps:
                  - name: Upload mapping text
                    run: cp app/build/outputs/mapping/release/mapping.txt dist/
                  - name: Upload mapping archive
                    run: zip -j mapping.zip dist/output
                  - name: Run retrace
                    run: retrace --help
                  - name: Run ReTrace tool
                    run: ReTrace.sh stacktrace.txt
            """.trimIndent()

        val violations =
            findWorkflowNoR8Violations(".github/workflows/publish.yml", positiveWorkflow, policyNote)
        assertEquals(
            listOf(
                ".github/workflows/publish.yml:5: references prohibited R8 mapping artifact (mapping.txt). $policyNote",
                ".github/workflows/publish.yml:7: references prohibited R8 mapping archive (mapping.zip). $policyNote",
                ".github/workflows/publish.yml:8: references prohibited R8 retrace tooling (retrace). $policyNote",
                ".github/workflows/publish.yml:9: references prohibited R8 retrace tooling (retrace). $policyNote",
                ".github/workflows/publish.yml:10: references prohibited R8 retrace tooling (retrace). $policyNote",
                ".github/workflows/publish.yml:11: references prohibited R8 retrace tooling (retrace). $policyNote",
            ),
            violations,
        )

        val negativeWorkflow =
            """
            jobs:
              release:
                steps:
                  # Do not upload mapping.txt, mapping.zip, or invoke retrace
                  - name: Check retraceable diagnostics
                    run: echo "retracing disabled for unminified builds"
            """.trimIndent()
        assertEquals(
            emptyList<String>(),
            findWorkflowNoR8Violations(".github/workflows/publish.yml", negativeWorkflow, policyNote),
        )
    }

    @Test
    fun noR8GradlePropertiesScannerCatchesEnableR8AndIgnoresComments() {
        val policyNote = "policy"
        val positiveProperties =
            """
            org.gradle.parallel=true
            android.enableR8=true
            android.enableR8.fullMode=true
              android.enableR8.optimizedResourceShrinking = true
            android.enableR8.fullMode: false
            """.trimIndent()

        val violations =
            findGradlePropertiesNoR8Violations("gradle.properties", positiveProperties, policyNote)
        assertEquals(
            listOf(
                "gradle.properties:2: configures prohibited R8 Gradle property (android.enableR8). $policyNote",
                "gradle.properties:3: configures prohibited R8 Gradle property (android.enableR8.fullMode). $policyNote",
                "gradle.properties:4: configures prohibited R8 Gradle property (android.enableR8.optimizedResourceShrinking). $policyNote",
                "gradle.properties:5: configures prohibited R8 Gradle property (android.enableR8.fullMode). $policyNote",
            ),
            violations,
        )

        val negativeProperties =
            """
            # android.enableR8.fullMode=true
              # android.enableR8=true
            ! android.enableR8.optimizedResourceShrinking=true
              !android.enableR8.fullMode=false
            org.gradle.parallel=true
            android.useAndroidX=true
            """.trimIndent()
        assertEquals(
            emptyList<String>(),
            findGradlePropertiesNoR8Violations("gradle.properties", negativeProperties, policyNote),
        )
    }
}
