import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.api.tasks.testing.logging.TestLogEvent
import org.gradle.process.CommandLineArgumentProvider
import java.time.Duration

plugins {
    alias(libs.plugins.android.application)
    // AGP 9 has built-in Kotlin support: applying the
    // org.jetbrains.kotlin.android plugin is a hard error since AGP 9.0
    // (first publish run on the new toolchain, Dec 1, 2026). The Compose
    // compiler plugin below is still applied explicitly.
    alias(libs.plugins.kotlin.compose)
}

val isImportBuild =
    providers.gradleProperty("linkpoint.importBuild").orNull?.toBoolean() == true
val hasCoreTestFixtures =
    rootProject.layout.projectDirectory.dir("core/src/testFixtures").asFile.isDirectory
val hasAppTestSources =
    !isImportBuild && layout.projectDirectory.dir("src/test").asFile.isDirectory
val hasAppBenchmarkTestSources =
    !isImportBuild && layout.projectDirectory.dir("src/benchmarkTest/kotlin").asFile.isDirectory
val nativeTexcompTestSource = layout.projectDirectory.file("src/test/cpp/linkpoint_texcomp_test.cpp")
val hasNativeTexcompTestSource =
    !isImportBuild && nativeTexcompTestSource.asFile.isFile
val nativeJ2kTestSource = layout.projectDirectory.file("src/test/cpp/linkpoint_j2k_test.cpp")
val nativeJ2kCorpusDir = rootProject.layout.projectDirectory.dir("core/src/test/resources/j2k")
val hasNativeJ2kTestSource =
    !isImportBuild && nativeJ2kTestSource.asFile.isFile && nativeJ2kCorpusDir.asFile.isDirectory

val robolectricSdk =
    configurations.create("robolectricSdk") {
        isCanBeConsumed = false
        isCanBeResolved = true
    }

val prepareRobolectricDependencies =
    tasks.register<Sync>("prepareRobolectricDependencies") {
        from(robolectricSdk)
        into(layout.buildDirectory.dir("robolectric-deps"))
    }

class RobolectricOfflineArgProvider(
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    val dependencyDir: Provider<java.io.File>,
) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> = listOf(
        "-Drobolectric.offline=true",
        "-Drobolectric.dependency.dir=${dependencyDir.get().absolutePath}",
    )
}

android {
    namespace = "app.linkpoint.viewer"
    compileSdk = 37
    ndkVersion = "28.2.13676358"

    fun readDotEnvValue(
        dotEnvText: String?,
        key: String,
    ): String? {
        if (dotEnvText.isNullOrEmpty()) return null
        return dotEnvText
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { line ->
                val idx = line.indexOf('=')
                if (idx <= 0) {
                    null
                } else {
                    val k = line.substring(0, idx).trim()
                    val v =
                        line
                            .substring(idx + 1)
                            .trim()
                            .removeSurrounding("\"")
                            .removeSurrounding("'")
                    k to v
                }
            }.firstOrNull { it.first == key }
            ?.second
    }

    fun escapeBuildConfigString(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    fun normalizeBugReportKey(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        return if (trimmed == "BUG_REPORT_KEY_DEFAULT_VALUE") "" else trimmed
    }

    val dotEnvText =
        providers.fileContents(rootProject.layout.projectDirectory.file(".env")).asText.orNull
            ?: providers.fileContents(layout.projectDirectory.file(".env")).asText.orNull

    defaultConfig {
        applicationId = "app.linkpoint.viewer"
        minSdk = 29
        targetSdk = 37
        // Keep defaultConfig version fields static so BuildConfig stays stable
        // and Gradle configuration/compilation caches are reused across CI runs.
        // Per-run release versions are injected lazily into release variant
        // outputs via androidComponents below.
        versionCode = 1
        versionName = "2.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        val bugReportEndpoint =
            (
                providers.gradleProperty("bugReportEndpoint").orNull?.takeIf { it.isNotBlank() }
                    ?: providers.environmentVariable("BUG_REPORT_ENDPOINT").orNull?.takeIf { it.isNotBlank() }
                    ?: readDotEnvValue(dotEnvText, "BUG_REPORT_ENDPOINT")?.takeIf { it.isNotBlank() }
                    ?: "https://bug-report-endpoint.kalaeon.workers.dev/report"
                ).trim()
        buildConfigField("String", "BUG_REPORT_ENDPOINT", escapeBuildConfigString(bugReportEndpoint))
    }

    // Release signing is supplied externally via environment variables
    // (RELEASE_KEYSTORE_PATH, RELEASE_STORE_PASSWORD, RELEASE_KEY_ALIAS,
    // RELEASE_KEY_PASSWORD). Local unconfigured release builds remain unsigned
    // (app-release-unsigned.apk). Pass -PrequireReleaseSigning=true in CI
    // publish workflows to fail closed if any signing variable is missing.
    val releaseKeystorePath =
        providers.environmentVariable("RELEASE_KEYSTORE_PATH").orNull?.takeIf { it.isNotBlank() }
    val releaseStorePassword =
        providers.environmentVariable("RELEASE_STORE_PASSWORD").orNull?.takeIf { it.isNotBlank() }
    val releaseKeyAlias = providers.environmentVariable("RELEASE_KEY_ALIAS").orNull?.takeIf { it.isNotBlank() }
    val releaseKeyPassword = providers.environmentVariable("RELEASE_KEY_PASSWORD").orNull?.takeIf { it.isNotBlank() }
    val requireReleaseSigning =
        providers.gradleProperty("requireReleaseSigning").orNull.equals("true", ignoreCase = true)

    val missingReleaseSigningVars =
        buildList {
            if (releaseKeystorePath == null) add("RELEASE_KEYSTORE_PATH")
            if (releaseStorePassword == null) add("RELEASE_STORE_PASSWORD")
            if (releaseKeyAlias == null) add("RELEASE_KEY_ALIAS")
            if (releaseKeyPassword == null) add("RELEASE_KEY_PASSWORD")
        }
    val hasReleaseSigning = missingReleaseSigningVars.isEmpty()

    if (requireReleaseSigning) {
        if (!hasReleaseSigning) {
            throw org.gradle.api.GradleException(
                "Release signing is required (-PrequireReleaseSigning=true), " +
                    "but missing environment variable(s): ${missingReleaseSigningVars.joinToString(", ")}",
            )
        }
        val keystoreFile = rootProject.file(releaseKeystorePath!!)
        if (!keystoreFile.isFile) {
            throw org.gradle.api.GradleException(
                "Release signing is required (-PrequireReleaseSigning=true), " +
                    "but RELEASE_KEYSTORE_PATH does not point to an existing file.",
            )
        }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(releaseKeystorePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            // Debug / AI Studio builds carry the ingest key when it is
            // explicitly configured (-PdebugBugReportKey, BUG_REPORT_KEY env,
            // or .env) so emulator bug reports actually upload instead of
            // queueing forever (Joe, Dec 14, 2026). CI verify never passes
            // the secret, so CI-built debug artifacts stay blank, and
            // AutoBugReporter's test-runtime guard blocks remote uploads
            // from unit tests even when a key is configured locally.
            val debugBugReportKey =
                normalizeBugReportKey(
                    providers.gradleProperty("debugBugReportKey").orNull?.takeIf { it.isNotBlank() }
                        ?: providers.environmentVariable("BUG_REPORT_KEY").orNull?.takeIf { it.isNotBlank() }
                        ?: readDotEnvValue(dotEnvText, "BUG_REPORT_KEY")?.takeIf { it.isNotBlank() },
                )
            buildConfigField("String", "BUG_REPORT_KEY", escapeBuildConfigString(debugBugReportKey))
            isPseudoLocalesEnabled = true
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            val releaseBugReportKey =
                normalizeBugReportKey(
                    providers.gradleProperty("bugReportKey").orNull?.takeIf { it.isNotBlank() }
                        ?: providers.environmentVariable("BUG_REPORT_KEY").orNull?.takeIf { it.isNotBlank() }
                        ?: readDotEnvValue(dotEnvText, "BUG_REPORT_KEY")?.takeIf { it.isNotBlank() },
                )
            buildConfigField("String", "BUG_REPORT_KEY", escapeBuildConfigString(releaseBugReportKey))
            // Joe's directive (Dec 15, 2026): do NOT minify the shipped
            // app. R8 kept stripping components the app needs at startup
            // (#577 Room WorkDatabase_Impl; 2.0.484 ML Kit registrars),
            // killing release builds before splash. Keep rules are not
            // the fix; minification stays off.
            isMinifyEnabled = false
            isShrinkResources = false
            ndk {
                // Release APKs intentionally ship ARM ABIs only (verified by
                // tools/ci/verify_apk_native_alignment.py); ChromeOS runs ARM
                // binaries via binary translation.
                //noinspection ChromeOsAbiSupport
                abiFilters += listOf("arm64-v8a", "armeabi-v7a")
                debugSymbolLevel = "FULL"
            }
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        generateLocaleConfig = true
    }
    packaging {
        resources {
            excludes +=
                setOf(
                    "/META-INF/{AL2.0,LGPL2.1}",
                    "META-INF/LICENSE*",
                    "META-INF/NOTICE*",
                    "META-INF/DEPENDENCIES",
                    "META-INF/*.txt",
                    "META-INF/com.android.tools/**",
                    "DebugProbesKt.bin",
                )
        }
    }
    bundle {
        language {
            // Keep all language resources packaged so the in-app language picker works
            // offline without Play Core dynamic language splits.
            enableSplit = false
        }
    }
    sourceSets {
        if (hasAppBenchmarkTestSources) {
            getByName("test") {
                kotlin.directories.add("src/benchmarkTest/kotlin")
            }
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
        unitTests.all { test ->
            test.enabled = hasAppTestSources
            test.exclude("**/*BenchmarkTest.class")
            test.maxHeapSize = "2g"
            test.maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1)
            test.timeout.set(Duration.ofMinutes(5))
            test.dependsOn(prepareRobolectricDependencies)
            test.jvmArgumentProviders.add(
                RobolectricOfflineArgProvider(
                    prepareRobolectricDependencies.map { it.destinationDir },
                ),
            )
            test.testLogging {
                events(TestLogEvent.FAILED, TestLogEvent.SKIPPED)
                exceptionFormat = TestExceptionFormat.FULL
                showExceptions = true
                showCauses = true
                showStackTraces = true
            }
        }
        managedDevices {
            localDevices {
                create("pixel6Api34Atd") {
                    device = "Pixel 6"
                    apiLevel = 34
                    systemImageSource = "aosp-atd"
                    // Explicit ABI: without it the AGP 9.5 managed-device setup
                    // task queries an unset testedAbi provider and dies with
                    // MissingValueException before the emulator even starts
                    // (Publish #588-#590), blocking every release.
                    testedAbi = "x86_64"
                }
            }
        }
    }

    lint {
        abortOnError = true
        warningsAsErrors = true
        checkReleaseBuilds = true
        // Release APKs intentionally ship ARM ABIs only (arm64-v8a, armeabi-v7a),
        // enforced by tools/ci/verify_apk_native_alignment.py.
        informational += "ChromeOsAbiSupport"
        informational += "LintBaseline"
        informational += "ObsoleteLintCustomCheck"
        error += "LintBaselineFixed"
    }
}

abstract class StampReleaseManifestTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val mergedManifest: RegularFileProperty

    @get:OutputFile
    abstract val updatedManifest: RegularFileProperty

    @get:Input
    abstract val versionCode: Property<Int>

    @get:Input
    abstract val versionName: Property<String>

    @TaskAction
    fun stamp() {
        val code = versionCode.get()
        val name = versionName.get()
        var manifest = mergedManifest.get().asFile.readText(Charsets.UTF_8)
        manifest =
            manifest.replace(
                Regex("""android:versionCode="[^"]*""""),
                """android:versionCode="$code"""",
            )
        manifest =
            manifest.replace(
                Regex("""android:versionName="[^"]*""""),
                Regex.escapeReplacement("""android:versionName="$name""""),
            )
        val outFile = updatedManifest.get().asFile
        outFile.parentFile?.mkdirs()
        outFile.writeText(manifest, Charsets.UTF_8)
    }
}

val releaseVersionCode =
    providers
        .environmentVariable("LINKPOINT_VERSION_CODE")
        .orElse(providers.gradleProperty("linkpointVersionCode"))
        .map { it.toIntOrNull() ?: 1 }
        .orElse(1)
val releaseVersionName =
    providers
        .environmentVariable("LINKPOINT_VERSION_NAME")
        .orElse(providers.gradleProperty("linkpointVersionName"))
        .orElse("2.0.0")

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        val taskName = "stamp${variant.name.replaceFirstChar { it.uppercaseChar() }}ManifestVersion"
        val stampTask =
            tasks.register<StampReleaseManifestTask>(taskName) {
                versionCode.set(releaseVersionCode)
                versionName.set(releaseVersionName)
            }
        variant.artifacts
            .use(stampTask)
            .wiredWithFiles(
                StampReleaseManifestTask::mergedManifest,
                StampReleaseManifestTask::updatedManifest,
            ).toTransform(com.android.build.api.artifact.SingleArtifact.MERGED_MANIFEST)
    }
}

dependencies {
    implementation(project(":core"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons.extended)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.webkit)
    implementation(libs.androidx.window)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.filament.android)
    implementation(libs.filamat.android)
    implementation(libs.stream.webrtc.android)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.media3.ui)
    implementation(libs.media3.session)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.okhttp)
    implementation(libs.mlkit.language.id)
    implementation(libs.mlkit.translate)
    implementation(libs.zxing.core)
    implementation(libs.play.services.code.scanner)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    if (hasCoreTestFixtures) {
        testImplementation(testFixtures(project(":core")))
    }
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core.ktx)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.compose.ui.test.junit4)
    robolectricSdk(libs.robolectric.android.all)
    // Real org.json for JVM unit tests (android.jar's copy is a stub that
    // returns defaults); the app itself uses the platform's org.json.
    testImplementation(libs.org.json)
    debugImplementation(platform(libs.compose.bom))
    debugImplementation(libs.compose.ui.test.manifest)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.test.core.ktx)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.compose.ui.test.junit4)
    // Expose WorkManager (already pulled in transitively by androidx.glance:glance-appwidget)
    // to androidTest so StartupSmokeInstrumentationTest can verify WorkDatabase_Impl.
    androidTestImplementation(libs.androidx.work.runtime) {
        isTransitive = false
    }
}

// Kotlin 2.4 removed the legacy android.kotlinOptions String jvmTarget
// (a hard script-compilation error, CI Dec 1, 2026); the compilerOptions
// DSL is the replacement, matching core/ and mockgrid/.
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
        freeCompilerArgs.add("-Xreturn-value-checker=check")
    }
}

internal object DesignTokenCodegen {
    private val baseColorOrder =
        listOf(
            "bg",
            "surf",
            "surf2",
            "ink",
            "ink2",
            "pri",
            "onpri",
            "priC",
            "onpriC",
            "sec",
            "onsec",
            "sec2",
            "bdg",
            "onbdg",
            "info",
            "outv",
            "ok",
            "err",
            "warn",
            "sky1",
            "sky2",
            "gnd",
            "gnd2",
        )

    private val surfaceTokenOrder =
        listOf(
            "surfaceDim",
            "surfaceContainerLowest",
            "surfaceContainerLow",
            "surfaceContainer",
            "surfaceContainerHigh",
            "surfaceContainerHighest",
            "surfaceBright",
        )

    private fun escapeKotlinString(raw: String): String = raw.replace("\\", "\\\\").replace("\"", "\\\"")

    private fun hexToKotlinLong(hex: String): String {
        val clean = hex.removePrefix("#").uppercase()
        require(clean.length == 6 && clean.all { it in '0'..'9' || it in 'A'..'F' }) {
            "Invalid 6-digit hex color: $hex"
        }
        return "0xFF$clean"
    }

    private fun hexAlphaToKotlinLong(hex: String): String {
        val clean = hex.removePrefix("#").uppercase()
        require(
            (clean.length == 6 || clean.length == 8) &&
                clean.all { it in '0'..'9' || it in 'A'..'F' },
        ) {
            "Invalid hex color: $hex"
        }
        return if (clean.length == 6) {
            "0xFF$clean"
        } else {
            // CSS #RRGGBBAA -> Android ARGB 0xAARRGGBB
            "0x${clean.substring(6, 8)}${clean.substring(0, 6)}"
        }
    }

    private fun formatDp(value: Number): String {
        val d = value.toDouble()
        return if (d == d.toLong().toDouble()) "${d.toLong()}.dp" else "$d.dp"
    }

    private fun formatFloat(value: Number): String {
        val d = value.toDouble()
        return "${d}f"
    }

    @Suppress("UNCHECKED_CAST")
    fun render(snapshotFile: java.io.File): Map<String, String> {
        val parsed = groovy.json.JsonSlurper().parse(snapshotFile) as Map<String, Any?>
        val layouts = parsed["layouts"] as List<Map<String, Any?>>
        val palettes = parsed["palettes"] as List<Map<String, Any?>>
        val layoutAliases = parsed["layoutAliases"] as Map<String, String>
        val paletteAliases = parsed["paletteAliases"] as Map<String, String>

        return mapOf(
            "GeneratedCanonicalLayoutPacks.kt" to renderLayoutPacks(layouts, layoutAliases),
            "GeneratedCanonicalPalettes.kt" to renderPalettes(palettes, paletteAliases),
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun renderLayoutPacks(
        layouts: List<Map<String, Any?>>,
        aliases: Map<String, String>,
    ): String = buildString {
        appendLine(
            "// AUTO-GENERATED by :app:generateDesignTokens from " +
                "app/src/main/design-tokens/canonical-tokens.json.",
        )
        appendLine("// Do not edit by hand. Run `./gradlew :app:generateDesignTokens` to regenerate.")
        appendLine("package app.linkpoint.viewer.theme")
        appendLine()
        appendLine("import androidx.compose.ui.text.font.FontFamily")
        appendLine("import androidx.compose.ui.unit.dp")
        appendLine()
        appendLine("/** Immutable canonical layout packs generated from linkpoint-design layouts.js. */")
        appendLine("object CanonicalLayoutPacks {")
        for (layout in layouts) {
            val constName = layout["constName"] as String
            val androidKey = escapeKotlinString(layout["androidKey"] as String)
            val name = escapeKotlinString(layout["name"] as String)
            val subtitle = escapeKotlinString(layout["subtitle"] as String)
            val navChrome = layout["navChrome"] as String
            val cornerSmall = formatDp(layout["cornerSmallDp"] as Number)
            val cornerMedium = formatDp(layout["cornerMediumDp"] as Number)
            val cornerLarge = formatDp(layout["cornerLargeDp"] as Number)
            val navr = formatDp(layout["navrDp"] as Number)
            val borderWidth = formatDp(layout["borderWidthDp"] as Number)
            val useVoidBackground = layout["useVoidBackground"] as Boolean
            val uppercaseHeaders = layout["uppercaseHeaders"] as Boolean
            val displayFont = layout["displayFontFamily"] as String
            val bodyFont = layout["bodyFontFamily"] as String
            val spacingUnit = formatDp(layout["spacingUnitDp"] as Number)
            val headerLetterSpacing = formatFloat(layout["headerLetterSpacing"] as Number)
            val cornerProfile = layout["cornerProfile"] as String
            val densityProfile = layout["densityProfile"] as String
            val motionProfile = layout["motionProfile"] as String
            val shadowPolicy = layout["shadowPolicy"] as String
            val look = layout["look"] as Map<String, Any?>
            val lookHead = look["head"] as String
            val lookCard = look["card"] as String
            val lookSeg = look["seg"] as String
            val lookChips = look["chips"] as Boolean
            val lookGap = formatDp(look["gapDp"] as Number)
            val lookMeasure = (look["measureDp"] as? Number)?.let { formatDp(it) }

            appendLine("    val $constName = LayoutPack(")
            appendLine("        key = \"$androidKey\",")
            appendLine("        name = \"$name\",")
            appendLine("        subtitle = \"$subtitle\",")
            appendLine("        navChrome = NavChrome.$navChrome,")
            appendLine("        cornerSmall = $cornerSmall,")
            appendLine("        cornerMedium = $cornerMedium,")
            appendLine("        cornerLarge = $cornerLarge,")
            appendLine("        navr = $navr,")
            appendLine("        borderWidth = $borderWidth,")
            appendLine("        useVoidBackground = $useVoidBackground,")
            appendLine("        uppercaseHeaders = $uppercaseHeaders,")
            appendLine("        displayFontFamily = FontFamily.$displayFont,")
            appendLine("        bodyFontFamily = FontFamily.$bodyFont,")
            appendLine("        spacingUnit = $spacingUnit,")
            appendLine("        headerLetterSpacing = $headerLetterSpacing,")
            appendLine("        cornerProfile = CornerProfile.$cornerProfile,")
            appendLine("        densityProfile = DensityProfile.$densityProfile,")
            appendLine("        motionProfile = MotionProfile.$motionProfile,")
            appendLine("        shadowPolicy = ShadowPolicy.$shadowPolicy,")
            appendLine("        look = LayoutLook(")
            appendLine("            head = HeadStyle.$lookHead,")
            appendLine("            card = CardStyle.$lookCard,")
            appendLine("            seg = SegStyle.$lookSeg,")
            appendLine("            chips = $lookChips,")
            appendLine("            gap = $lookGap,")
            if (lookMeasure != null) {
                appendLine("            measure = $lookMeasure,")
            }
            appendLine("        ),")
            appendLine("    )")
            appendLine()
        }
        appendLine("    val ALL: List<LayoutPack> = listOf(")
        for (layout in layouts) {
            appendLine("        ${layout["constName"]},")
        }
        appendLine("    )")
        appendLine()
        appendLine("    val CANONICAL_KEYS: Set<String> = ALL.map { it.key }.toSet()")
        appendLine()
        appendLine("    val ALIASES: Map<String, String> = mapOf(")
        for ((alias, target) in aliases) {
            appendLine("        \"${escapeKotlinString(alias)}\" to \"${escapeKotlinString(target)}\",")
        }
        appendLine("    )")
        appendLine("}")
    }

    @Suppress("UNCHECKED_CAST")
    private fun StringBuilder.appendPaletteEffects(effects: Map<String, Any?>) {
        val shadows = effects["shadows"] as Map<String, Any?>
        appendLine("            effects = PaletteEffects(")
        appendLine("                shadows = ShadowEffect(")
        appendLine("                    enabled = ${shadows["enabled"] as Boolean},")
        appendLine("                    elevation = ${formatFloat(shadows["elevation"] as Number)},")
        appendLine("                    blur = ${formatFloat(shadows["blur"] as Number)},")
        appendLine("                    color = ${hexAlphaToKotlinLong(shadows["color"] as String)},")
        appendLine("                ),")
        val blur = effects["blur"] as? Map<String, Any?>
        if (blur != null) {
            appendLine("                blur = BlurEffect(")
            appendLine("                    enabled = ${blur["enabled"] as Boolean},")
            appendLine("                    radius = ${formatFloat(blur["radius"] as Number)},")
            appendLine("                ),")
        }
        val gradients = effects["gradients"] as? Map<String, Any?>
        if (gradients != null) {
            val stops = gradients["stops"] as List<Map<String, Any?>>
            appendLine("                gradients = GradientEffect(")
            appendLine("                    enabled = ${gradients["enabled"] as Boolean},")
            appendLine("                    angle = ${formatFloat(gradients["angle"] as Number)},")
            appendLine("                    stops = listOf(")
            for (stop in stops) {
                appendLine(
                    "                        GradientStop(" +
                        "offset = ${formatFloat(stop["offset"] as Number)}, " +
                        "color = ${hexToKotlinLong(stop["color"] as String)}),",
                )
            }
            appendLine("                    ),")
            appendLine("                ),")
        }
        val metallic = effects["metallic"] as? Map<String, Any?>
        if (metallic != null) {
            val grad = metallic["gradient"] as Map<String, String>
            appendLine("                metallic = MetallicEffect(")
            appendLine("                    enabled = ${metallic["enabled"] as Boolean},")
            appendLine("                    variant = MetallicVariant.${metallic["variant"] as String},")
            appendLine("                    gradient = MetallicGradient(")
            appendLine("                        base = ${hexToKotlinLong(grad.getValue("base"))},")
            appendLine("                        highlight = ${hexToKotlinLong(grad.getValue("highlight"))},")
            appendLine("                        shadow = ${hexToKotlinLong(grad.getValue("shadow"))},")
            appendLine("                        shimmer = ${hexToKotlinLong(grad.getValue("shimmer"))},")
            appendLine("                    ),")
            appendLine("                    intensity = ${formatFloat(metallic["intensity"] as Number)},")
            appendLine("                ),")
        }
        val overlays = effects["overlays"] as? Map<String, Any?>
        if (overlays != null) {
            appendLine("                overlays = OverlayEffect(")
            appendLine("                    enabled = ${overlays["enabled"] as Boolean},")
            appendLine("                    color = ${hexToKotlinLong(overlays["color"] as String)},")
            appendLine("                    opacity = ${formatFloat(overlays["opacity"] as Number)},")
            appendLine("                    blendMode = \"${escapeKotlinString(overlays["blendMode"] as String)}\",")
            appendLine("                ),")
        }
        val shimmer = effects["shimmer"] as? Map<String, Any?>
        if (shimmer != null) {
            appendLine("                shimmer = ShimmerEffect(")
            appendLine("                    enabled = ${shimmer["enabled"] as Boolean},")
            appendLine("                    speed = ${formatFloat(shimmer["speed"] as Number)},")
            appendLine("                    intensity = ${formatFloat(shimmer["intensity"] as Number)},")
            appendLine("                    angle = ${formatFloat(shimmer["angle"] as Number)},")
            appendLine("                ),")
        }
        appendLine("            ),")
    }

    @Suppress("UNCHECKED_CAST")
    private fun renderPalettes(
        palettes: List<Map<String, Any?>>,
        aliases: Map<String, String>,
    ): String = buildString {
        appendLine(
            "// AUTO-GENERATED by :app:generateDesignTokens from " +
                "app/src/main/design-tokens/canonical-tokens.json.",
        )
        appendLine("// Do not edit by hand. Run `./gradlew :app:generateDesignTokens` to regenerate.")
        appendLine("package app.linkpoint.viewer.theme")
        appendLine()
        appendLine("/** Immutable canonical colour palettes generated from linkpoint-design palettes.js. */")
        appendLine("object CanonicalPalettes {")
        appendLine("    val ALL: List<PaletteDef> = listOf(")
        for (palette in palettes) {
            val androidKey = escapeKotlinString(palette["androidKey"] as String)
            val name = escapeKotlinString(palette["name"] as String)
            val light = palette["light"] as Boolean
            val note = escapeKotlinString(palette["note"] as String)
            val colors = palette["colors"] as Map<String, String>
            val surfaceTokens = palette["surfaceTokens"] as Map<String, String>
            val effects = palette["effects"] as? Map<String, Any?>

            appendLine("        PaletteDef(")
            appendLine("            key = \"$androidKey\",")
            appendLine("            name = \"$name\",")
            appendLine("            light = $light,")
            appendLine("            note = \"$note\",")
            appendLine("            c = mapOf(")
            for (token in baseColorOrder) {
                val hex =
                    requireNotNull(colors[token]) {
                        "Missing color token '$token' in palette '$androidKey'"
                    }
                appendLine("                \"$token\" to ${hexToKotlinLong(hex)},")
            }
            appendLine("            ),")
            for (surfaceToken in surfaceTokenOrder) {
                val hex = surfaceTokens[surfaceToken]
                val expr = if (hex != null) hexToKotlinLong(hex) else "null"
                appendLine("            $surfaceToken = $expr,")
            }
            if (effects != null) {
                appendPaletteEffects(effects)
            }
            appendLine("        ),")
        }
        appendLine("    )")
        appendLine()
        appendLine("    val CANONICAL_KEYS: Set<String> = ALL.map { it.key }.toSet()")
        appendLine()
        appendLine("    val ALIASES: Map<String, String> = mapOf(")
        for ((alias, target) in aliases) {
            appendLine("        \"${escapeKotlinString(alias)}\" to \"${escapeKotlinString(target)}\",")
        }
        appendLine("    )")
        appendLine()
        appendLine("    val FAMILIES: Map<String, PaletteFamily> = mapOf(")
        for (palette in palettes) {
            val androidKey = escapeKotlinString(palette["androidKey"] as String)
            val family = palette["family"] as String
            appendLine("        \"$androidKey\" to PaletteFamily.$family,")
        }
        appendLine("    )")
        appendLine("}")
    }
}

abstract class GenerateDesignTokensTask : org.gradle.api.DefaultTask() {
    @get:org.gradle.api.tasks.InputFile
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val snapshotFile: org.gradle.api.file.RegularFileProperty

    @get:org.gradle.api.tasks.OutputFile
    abstract val layoutPacksOutputFile: org.gradle.api.file.RegularFileProperty

    @get:org.gradle.api.tasks.OutputFile
    abstract val palettesOutputFile: org.gradle.api.file.RegularFileProperty

    @org.gradle.api.tasks.TaskAction
    fun generate() {
        val rendered = DesignTokenCodegen.render(snapshotFile.get().asFile)
        val layoutOut = layoutPacksOutputFile.get().asFile
        layoutOut.parentFile?.mkdirs()
        layoutOut.writeText(rendered.getValue("GeneratedCanonicalLayoutPacks.kt"), Charsets.UTF_8)
        val palettesOut = palettesOutputFile.get().asFile
        palettesOut.parentFile?.mkdirs()
        palettesOut.writeText(rendered.getValue("GeneratedCanonicalPalettes.kt"), Charsets.UTF_8)
    }
}

@org.gradle.api.tasks.CacheableTask
abstract class VerifyDesignTokensParityTask : org.gradle.api.DefaultTask() {
    @get:org.gradle.api.tasks.InputFile
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val snapshotFile: org.gradle.api.file.RegularFileProperty

    @get:org.gradle.api.tasks.InputFile
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val layoutPacksFile: org.gradle.api.file.RegularFileProperty

    @get:org.gradle.api.tasks.InputFile
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val palettesFile: org.gradle.api.file.RegularFileProperty

    @get:org.gradle.api.tasks.OutputFile
    abstract val reportFile: org.gradle.api.file.RegularFileProperty

    @org.gradle.api.tasks.TaskAction
    fun verify() {
        val expected = DesignTokenCodegen.render(snapshotFile.get().asFile)
        val pairs =
            listOf(
                "GeneratedCanonicalLayoutPacks.kt" to layoutPacksFile.get().asFile,
                "GeneratedCanonicalPalettes.kt" to palettesFile.get().asFile,
            )
        val drifted = mutableListOf<String>()
        for ((fileName, actualFile) in pairs) {
            val expectedContent = expected.getValue(fileName)
            if (!actualFile.isFile) {
                drifted += "$fileName (missing)"
            } else if (actualFile.readText(Charsets.UTF_8) != expectedContent) {
                drifted += "$fileName (content differs from canonical-tokens.json)"
            }
        }
        if (drifted.isNotEmpty()) {
            throw org.gradle.api.GradleException(
                "Generated design token Kotlin catalogs are out of sync with canonical-tokens.json:\n" +
                    drifted.joinToString("\n") { " - $it" } +
                    "\nRun `./gradlew :app:generateDesignTokens` and commit the updated files.",
            )
        }
        val outFile = reportFile.get().asFile
        outFile.parentFile?.mkdirs()
        outFile.writeText("OK\n", Charsets.UTF_8)
    }
}

abstract class TestNativeTexcompTask
@javax.inject.Inject
constructor(
    private val execOperations: org.gradle.process.ExecOperations,
) : org.gradle.api.DefaultTask() {
    @get:org.gradle.api.tasks.InputFile
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val headerFile: org.gradle.api.file.RegularFileProperty

    @get:org.gradle.api.tasks.InputFile
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val sourceFile: org.gradle.api.file.RegularFileProperty

    @get:org.gradle.api.tasks.InputFile
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val testSourceFile: org.gradle.api.file.RegularFileProperty

    @get:org.gradle.api.tasks.Input
    abstract val compilerExecutable: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.OutputDirectory
    abstract val outputDir: org.gradle.api.file.DirectoryProperty

    @org.gradle.api.tasks.TaskAction
    fun runNativeTests() {
        val header = headerFile.get().asFile
        val source = sourceFile.get().asFile
        val testSource = testSourceFile.get().asFile
        val compiler = compilerExecutable.get()
        val outDir = outputDir.get().asFile
        outDir.mkdirs()

        val binaryName =
            if (System.getProperty("os.name").lowercase().contains("win")) {
                "linkpoint_texcomp_test.exe"
            } else {
                "linkpoint_texcomp_test"
            }
        val binary = outDir.resolve(binaryName)
        binary.delete()

        val compileResult =
            try {
                execOperations.exec {
                    commandLine(
                        compiler,
                        "-std=c++17",
                        "-O2",
                        "-Wall",
                        "-Wextra",
                        "-I${header.parentFile.absolutePath}",
                        source.absolutePath,
                        testSource.absolutePath,
                        "-o",
                        binary.absolutePath,
                    )
                    isIgnoreExitValue = true
                }
            } catch (e: Exception) {
                throw org.gradle.api.GradleException(
                    "C++ compiler '$compiler' was not found on PATH or could not be executed. " +
                        "Install a host C++17 compiler (c++) or set the CXX environment variable.",
                    e,
                )
            }
        if (compileResult.exitValue != 0) {
            throw org.gradle.api.GradleException(
                "Failed to compile linkpoint_texcomp_test with '$compiler' (exit code ${compileResult.exitValue}).",
            )
        }

        val testResult =
            execOperations.exec {
                commandLine(binary.absolutePath)
                isIgnoreExitValue = true
            }
        if (testResult.exitValue != 0) {
            throw org.gradle.api.GradleException(
                "linkpoint_texcomp_test failed (exit code ${testResult.exitValue}).",
            )
        }
    }
}

abstract class TestNativeJ2kTask
@javax.inject.Inject
constructor(
    private val execOperations: org.gradle.process.ExecOperations,
) : org.gradle.api.DefaultTask() {
    @get:org.gradle.api.tasks.InputFile
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val headerFile: org.gradle.api.file.RegularFileProperty

    @get:org.gradle.api.tasks.InputFile
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val sourceFile: org.gradle.api.file.RegularFileProperty

    @get:org.gradle.api.tasks.InputFile
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val testSourceFile: org.gradle.api.file.RegularFileProperty

    @get:org.gradle.api.tasks.InputDirectory
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val openjpegDir: org.gradle.api.file.DirectoryProperty

    @get:org.gradle.api.tasks.InputDirectory
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val corpusDir: org.gradle.api.file.DirectoryProperty

    @get:org.gradle.api.tasks.Input
    abstract val cCompilerExecutable: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.Input
    abstract val cxxCompilerExecutable: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.OutputDirectory
    abstract val outputDir: org.gradle.api.file.DirectoryProperty

    @org.gradle.api.tasks.TaskAction
    fun runNativeTests() {
        val header = headerFile.get().asFile
        val source = sourceFile.get().asFile
        val testSource = testSourceFile.get().asFile
        val opjDir = openjpegDir.get().asFile
        val corpus = corpusDir.get().asFile
        val cc = cCompilerExecutable.get()
        val cxx = cxxCompilerExecutable.get()
        val outDir = outputDir.get().asFile
        val objDir = outDir.resolve("obj")
        objDir.mkdirs()

        val isWindows = System.getProperty("os.name").lowercase().contains("win")
        val binary = outDir.resolve(if (isWindows) "linkpoint_j2k_test.exe" else "linkpoint_j2k_test")
        binary.delete()

        val openjpegSources =
            listOf(
                "bio.c",
                "cio.c",
                "dwt.c",
                "event.c",
                "function_list.c",
                "ht_dec.c",
                "image.c",
                "invert.c",
                "j2k.c",
                "jp2.c",
                "mct.c",
                "mqc.c",
                "openjpeg.c",
                "opj_clock.c",
                "opj_malloc.c",
                "pi.c",
                "sparse_array.c",
                "t1.c",
                "t2.c",
                "tcd.c",
                "tgt.c",
                "thread.c",
            )

        val objectFiles = mutableListOf<String>()
        for (cName in openjpegSources) {
            val cFile = opjDir.resolve(cName)
            val objFile = objDir.resolve("${cName.removeSuffix(".c")}.o")
            objFile.delete()
            val cResult =
                try {
                    execOperations.exec {
                        commandLine(
                            cc,
                            "-O2",
                            "-DOPJ_STATIC",
                            "-I${opjDir.absolutePath}",
                            "-c",
                            cFile.absolutePath,
                            "-o",
                            objFile.absolutePath,
                        )
                        isIgnoreExitValue = true
                    }
                } catch (e: Exception) {
                    throw org.gradle.api.GradleException(
                        "C compiler '$cc' was not found on PATH or could not be executed. " +
                            "Install a host C compiler (cc) or set the CC environment variable.",
                        e,
                    )
                }
            if (cResult.exitValue != 0) {
                throw org.gradle.api.GradleException(
                    "Failed to compile OpenJPEG source '$cName' with '$cc' (exit code ${cResult.exitValue}).",
                )
            }
            objectFiles += objFile.absolutePath
        }

        val linkCmd =
            mutableListOf(
                cxx,
                "-std=c++17",
                "-O2",
                "-Wall",
                "-Wextra",
                "-DOPJ_STATIC",
                "-I${header.parentFile.absolutePath}",
                "-I${opjDir.absolutePath}",
                source.absolutePath,
                testSource.absolutePath,
            )
        linkCmd.addAll(objectFiles)
        linkCmd.add("-o")
        linkCmd.add(binary.absolutePath)
        if (!isWindows) {
            linkCmd.add("-lm")
        }

        val compileResult =
            try {
                execOperations.exec {
                    commandLine(linkCmd)
                    isIgnoreExitValue = true
                }
            } catch (e: Exception) {
                throw org.gradle.api.GradleException(
                    "C++ compiler '$cxx' was not found on PATH or could not be executed. " +
                        "Install a host C++17 compiler (c++) or set the CXX environment variable.",
                    e,
                )
            }
        if (compileResult.exitValue != 0) {
            throw org.gradle.api.GradleException(
                "Failed to compile linkpoint_j2k_test with '$cxx' (exit code ${compileResult.exitValue}).",
            )
        }

        val testResult =
            execOperations.exec {
                commandLine(binary.absolutePath, corpus.absolutePath)
                isIgnoreExitValue = true
            }
        if (testResult.exitValue != 0) {
            throw org.gradle.api.GradleException(
                "linkpoint_j2k_test failed (exit code ${testResult.exitValue}).",
            )
        }
    }
}

val canonicalTokensSnapshot = layout.projectDirectory.file("src/main/design-tokens/canonical-tokens.json")
val generatedLayoutPacksKt =
    layout.projectDirectory.file(
        "src/main/kotlin/app/linkpoint/viewer/theme/GeneratedCanonicalLayoutPacks.kt",
    )
val generatedPalettesKt =
    layout.projectDirectory.file(
        "src/main/kotlin/app/linkpoint/viewer/theme/GeneratedCanonicalPalettes.kt",
    )

val generateDesignTokens =
    tasks.register<GenerateDesignTokensTask>("generateDesignTokens") {
        group = "design tokens"
        description =
            "Generates immutable Kotlin canonical layout pack and palette catalogs " +
            "from canonical-tokens.json."
        snapshotFile.set(canonicalTokensSnapshot)
        layoutPacksOutputFile.set(generatedLayoutPacksKt)
        palettesOutputFile.set(generatedPalettesKt)
    }

val verifyDesignTokensParity =
    tasks.register<VerifyDesignTokensParityTask>("verifyDesignTokensParity") {
        group = "verification"
        description = "Verifies checked-in generated design token Kotlin catalogs match canonical-tokens.json."
        snapshotFile.set(canonicalTokensSnapshot)
        layoutPacksFile.set(generatedLayoutPacksKt)
        palettesFile.set(generatedPalettesKt)
        reportFile.set(layout.buildDirectory.file("reports/design-tokens-parity.txt"))
        mustRunAfter(generateDesignTokens)
    }

val testNativeTexcomp =
    if (hasNativeTexcompTestSource) {
        tasks.register<TestNativeTexcompTask>("testNativeTexcomp") {
            group = "verification"
            description = "Compiles and runs host C++17 tests for linkpoint_texcomp using CXX or c++."
            headerFile.set(layout.projectDirectory.file("src/main/cpp/linkpoint_texcomp.h"))
            sourceFile.set(layout.projectDirectory.file("src/main/cpp/linkpoint_texcomp.cpp"))
            testSourceFile.set(nativeTexcompTestSource)
            compilerExecutable.set(
                providers
                    .environmentVariable("CXX")
                    .map { it.trim().ifEmpty { "c++" } }
                    .orElse("c++"),
            )
            outputDir.set(layout.buildDirectory.dir("native-tests/texcomp"))
        }
    } else {
        null
    }

val testNativeJ2k =
    if (hasNativeJ2kTestSource) {
        tasks.register<TestNativeJ2kTask>("testNativeJ2k") {
            group = "verification"
            description = "Compiles and runs host C++17 OpenJPEG decoder tests for linkpoint_j2k using CC/cc and CXX/c++."
            headerFile.set(layout.projectDirectory.file("src/main/cpp/linkpoint_j2k.h"))
            sourceFile.set(layout.projectDirectory.file("src/main/cpp/linkpoint_j2k.cpp"))
            testSourceFile.set(nativeJ2kTestSource)
            openjpegDir.set(layout.projectDirectory.dir("src/main/cpp/third_party/openjpeg"))
            corpusDir.set(nativeJ2kCorpusDir)
            cCompilerExecutable.set(
                providers
                    .environmentVariable("CC")
                    .map { it.trim().ifEmpty { "cc" } }
                    .orElse("cc"),
            )
            cxxCompilerExecutable.set(
                providers
                    .environmentVariable("CXX")
                    .map { it.trim().ifEmpty { "c++" } }
                    .orElse("c++"),
            )
            outputDir.set(layout.buildDirectory.dir("native-tests/j2k"))
        }
    } else {
        null
    }

tasks.named("check") {
    dependsOn(verifyDesignTokensParity)
    testNativeTexcomp?.let { dependsOn(it) }
    testNativeJ2k?.let { dependsOn(it) }
}

if (hasAppBenchmarkTestSources) {
    tasks.register<Test>("benchmarkTest") {
        group = "verification"
        description = "Runs opt-in wall-clock microbenchmark tests for :app in isolation."
        useJUnit()
        include("**/*BenchmarkTest.class")
        maxHeapSize = "2g"
        maxParallelForks = 1
        timeout.set(Duration.ofMinutes(10))
        dependsOn(prepareRobolectricDependencies)
        jvmArgumentProviders.add(
            RobolectricOfflineArgProvider(
                prepareRobolectricDependencies.map { it.destinationDir },
            ),
        )
        testLogging {
            events(TestLogEvent.FAILED, TestLogEvent.SKIPPED)
            exceptionFormat = TestExceptionFormat.FULL
            showExceptions = true
            showCauses = true
            showStackTraces = true
        }
    }

    afterEvaluate {
        val debugUnitTestTask = tasks.findByName("testDebugUnitTest") as? Test ?: return@afterEvaluate
        tasks.named<Test>("benchmarkTest").configure {
            testClassesDirs = debugUnitTestTask.testClassesDirs
            classpath = debugUnitTestTask.classpath
        }
    }
}
