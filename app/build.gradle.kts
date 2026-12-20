import com.sun.management.OperatingSystemMXBean
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.api.tasks.testing.logging.TestLogEvent
import org.gradle.process.CommandLineArgumentProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.management.ManagementFactory
import java.time.Duration

plugins {
    alias(libs.plugins.android.application)
    // AGP 9 has built-in Kotlin support: applying the
    // org.jetbrains.kotlin.android plugin is a hard error since AGP 9.0
    // (first publish run on the new toolchain, Dec 1, 2026). The Compose
    // compiler plugin below is still applied explicitly.
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

apply(from = rootProject.file("gradle/signing.gradle.kts"))

val hasLocalTestSuites =
    rootProject.layout.projectDirectory.dir("app/src/test").asFile.isDirectory ||
        rootProject.layout.projectDirectory.dir("core/src/test").asFile.isDirectory ||
        rootProject.layout.projectDirectory.dir("mockgrid").asFile.isDirectory
val isImportBuild =
    providers.gradleProperty("linkpoint.importBuild").orNull?.toBoolean() == true ||
        !hasLocalTestSuites
val hasCoreTestFixtures =
    !isImportBuild && rootProject.layout.projectDirectory.dir("core/src/testFixtures").asFile.isDirectory
val hasAppTestSources =
    !isImportBuild && layout.projectDirectory.dir("src/test").asFile.isDirectory
val hasAppBenchmarkTestSources =
    !isImportBuild && layout.projectDirectory.dir("src/benchmarkTest/kotlin").asFile.isDirectory
val hasAndroidTestSources =
    !isImportBuild && layout.projectDirectory.dir("src/androidTest").asFile.isDirectory
val hasAnyUnitTestSources = hasAppTestSources || hasAppBenchmarkTestSources
val nativeTexcompTestSource = layout.projectDirectory.file("src/test/cpp/linkpoint_texcomp_test.cpp")
val hasNativeTexcompTestSource =
    !isImportBuild && nativeTexcompTestSource.asFile.isFile
val nativeJ2kTestSource = layout.projectDirectory.file("src/test/cpp/linkpoint_j2k_test.cpp")
val nativeJ2kCorpusDir = rootProject.layout.projectDirectory.dir("core/src/test/resources/j2k")
val hasNativeJ2kTestSource =
    !isImportBuild && nativeJ2kTestSource.asFile.isFile && nativeJ2kCorpusDir.asFile.isDirectory
val nativeVorbisTestSource = layout.projectDirectory.file("src/test/cpp/linkpoint_vorbis_test.cpp")
val hasNativeVorbisTestSource =
    !isImportBuild && nativeVorbisTestSource.asFile.isFile
val filamentMaterialsSourceDir = rootProject.layout.projectDirectory.dir("materials")
val compileMaterialsScript = rootProject.layout.projectDirectory.file("tools/compile_materials.sh")
val matcSha256Manifest = rootProject.layout.projectDirectory.file("tools/ci/filament_matc.sha256")
val hasFilamentMaterialSources =
    filamentMaterialsSourceDir.asFile.isDirectory &&
        compileMaterialsScript.asFile.isFile &&
        matcSha256Manifest.asFile.isFile

@org.gradle.api.tasks.CacheableTask
abstract class CompileFilamentMaterialsTask
@javax.inject.Inject
constructor(
    private val execOperations: org.gradle.process.ExecOperations,
) : org.gradle.api.DefaultTask() {
    @get:org.gradle.api.tasks.InputDirectory
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val materialsDir: org.gradle.api.file.DirectoryProperty

    @get:org.gradle.api.tasks.InputFile
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val compileScript: org.gradle.api.file.RegularFileProperty

    @get:org.gradle.api.tasks.InputFile
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val matcManifestFile: org.gradle.api.file.RegularFileProperty

    @get:org.gradle.api.tasks.Input
    abstract val filamentVersion: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.OutputDirectory
    abstract val outputDir: org.gradle.api.file.DirectoryProperty

    private fun resolveMatcExecutable(version: String): File {
        val isWindows = System.getProperty("os.name").lowercase().contains("win")
        val exeName = if (isWindows) "matc.exe" else "matc"

        val envMatc = System.getenv("MATC")?.trim()?.takeIf { it.isNotEmpty() }
        if (envMatc != null) {
            val candidate = File(envMatc)
            if (candidate.isFile && candidate.canExecute()) {
                return candidate
            }
            throw org.gradle.api.GradleException(
                "MATC environment variable points to '$envMatc', which does not exist or is not executable. " +
                    "Install Filament v$version tools (on Linux run ./tools/ci/setup_filament_matc.sh) or unset MATC.",
            )
        }

        val pathEnv = System.getenv("PATH").orEmpty()
        for (dir in pathEnv.split(File.pathSeparatorChar)) {
            if (dir.isBlank()) continue
            val candidate = File(dir, exeName)
            if (candidate.isFile && candidate.canExecute()) {
                return candidate
            }
        }

        val installDir =
            System.getenv("FILAMENT_INSTALL_DIR")?.trim()?.takeIf { it.isNotEmpty() }
                ?: run {
                    val tempRoot = System.getenv("RUNNER_TEMP")?.trim()?.takeIf { it.isNotEmpty() } ?: "/tmp"
                    "$tempRoot/filament-$version"
                }
        val cachedMatc = File(installDir, "filament/bin/$exeName")
        if (cachedMatc.isFile && cachedMatc.canExecute()) {
            return cachedMatc
        }

        throw org.gradle.api.GradleException(
            "Filament 'matc' binary (v$version) was not found in MATC, PATH, or cached at '${cachedMatc.absolutePath}'.\n" +
                "To install the pinned matc toolchain:\n" +
                "  - Linux: run `./tools/ci/setup_filament_matc.sh`\n" +
                "  - macOS/Windows/Linux: download Filament v$version from " +
                "https://github.com/google/filament/releases/tag/v$version and set MATC=/path/to/filament/bin/$exeName " +
                "or add it to PATH.",
        )
    }

    @org.gradle.api.tasks.TaskAction
    fun compile() {
        val version = filamentVersion.get()
        val matcBinary = resolveMatcExecutable(version)
        val script = compileScript.get().asFile
        val out = outputDir.get().asFile
        if (out.exists()) {
            out.listFiles { f -> f.isFile && f.extension == "filamat" }?.forEach { it.delete() }
        }
        out.mkdirs()

        val result =
            execOperations.exec {
                commandLine("bash", script.absolutePath)
                environment("MATC", matcBinary.absolutePath)
                environment("OUT_DIR", out.absolutePath)
                isIgnoreExitValue = true
            }
        if (result.exitValue != 0) {
            throw org.gradle.api.GradleException(
                "Filament material compilation failed (exit code ${result.exitValue}) using '${matcBinary.absolutePath}'.",
            )
        }
    }
}

@org.gradle.work.DisableCachingByDefault(because = "Copies locally compiled .filamat files into variant assets.")
abstract class StageFilamentMaterialsAssetsTask : org.gradle.api.DefaultTask() {
    @get:org.gradle.api.tasks.InputDirectory
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val compiledMaterialsDir: org.gradle.api.file.DirectoryProperty

    @get:org.gradle.api.tasks.OutputDirectory
    abstract val outputAssetsDir: org.gradle.api.file.DirectoryProperty

    @org.gradle.api.tasks.TaskAction
    fun stage() {
        val srcDir = compiledMaterialsDir.get().asFile
        val dstMaterialsDir = outputAssetsDir.get().asFile.resolve("materials")
        dstMaterialsDir.deleteRecursively()
        dstMaterialsDir.mkdirs()
        srcDir
            .listFiles { f -> f.isFile && f.extension == "filamat" }
            .orEmpty()
            .sortedBy { it.name }
            .forEach { srcFile ->
                srcFile.copyTo(dstMaterialsDir.resolve(srcFile.name), overwrite = true)
            }
    }
}

val compileFilamentMaterials =
    if (hasFilamentMaterialSources) {
        tasks.register<CompileFilamentMaterialsTask>("compileFilamentMaterials") {
            group = "build"
            description = "Compiles Filament .mat shader sources into mobile .filamat bundles using pinned matc."
            materialsDir.set(filamentMaterialsSourceDir)
            compileScript.set(compileMaterialsScript)
            matcManifestFile.set(matcSha256Manifest)
            filamentVersion.set(libs.versions.filament)
            outputDir.set(layout.buildDirectory.dir("generated/assets/materials"))
        }
    } else {
        null
    }

class GeneratedMaterialsDirArgProvider(
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    val materialsDir: Provider<java.io.File>,
) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> = listOf(
        "-Dlinkpoint.generated.materials.dir=${materialsDir.get().absolutePath}",
    )
}

@org.gradle.api.tasks.CacheableTask
abstract class GenerateAppFunctionsSchemaTask
@javax.inject.Inject
constructor(
    private val execOperations: org.gradle.process.ExecOperations,
) : org.gradle.api.DefaultTask() {
    @get:org.gradle.api.tasks.Classpath
    abstract val generatorClasspath: org.gradle.api.file.ConfigurableFileCollection

    @get:org.gradle.api.tasks.Input
    abstract val mainClassName: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.Input
    abstract val assetFileName: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.OutputDirectory
    abstract val outputAssetsDir: org.gradle.api.file.DirectoryProperty

    @org.gradle.api.tasks.TaskAction
    fun generate() {
        val outDir = outputAssetsDir.get().asFile
        outDir.mkdirs()
        val outFile = outDir.resolve(assetFileName.get())
        val result =
            execOperations.javaexec {
                classpath(generatorClasspath)
                mainClass.set(mainClassName.get())
                args(outFile.absolutePath)
                isIgnoreExitValue = true
            }
        if (result.exitValue != 0 || !outFile.isFile || outFile.length() == 0L) {
            throw org.gradle.api.GradleException(
                "AppFunctions XML schema generation failed (exit code ${result.exitValue}) for '${outFile.absolutePath}'.",
            )
        }
    }
}

val appFunctionsGeneratorClasspath =
    configurations.create("appFunctionsGeneratorClasspath") {
        isCanBeConsumed = false
        isCanBeResolved = true
    }

val robolectricSdk =
    if (hasAnyUnitTestSources) {
        configurations.create("robolectricSdk") {
            isCanBeConsumed = false
            isCanBeResolved = true
        }
    } else {
        null
    }

val prepareRobolectricDependencies =
    robolectricSdk?.let { sdkConfig ->
        tasks.register<Sync>("prepareRobolectricDependencies") {
            from(sdkConfig)
            into(layout.buildDirectory.dir("robolectric-deps"))
        }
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

class BenchmarkReportDirArgProvider(
    @get:Internal
    val reportDir: Provider<Directory>,
) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> = listOf(
        "-Dlinkpoint.benchmark.reportDir=${reportDir.get().asFile.absolutePath}",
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

        val ccachePath =
            (
                providers.gradleProperty("linkpoint.ccachePath").orNull?.takeIf { it.isNotBlank() }
                    ?: providers.environmentVariable("CCACHE_PATH").orNull?.takeIf { it.isNotBlank() }
                )?.trim()
        if (!ccachePath.isNullOrEmpty()) {
            externalNativeBuild {
                cmake {
                    arguments +=
                        listOf(
                            "-DCMAKE_C_COMPILER_LAUNCHER=$ccachePath",
                            "-DCMAKE_CXX_COMPILER_LAUNCHER=$ccachePath",
                        )
                }
            }
        }
    }

    val hasDebugSigning = project.extra["linkpointHasDebugSigning"] as Boolean
    val debugKeystoreFile = project.extra["linkpointDebugKeystoreFile"] as File?
    val debugKeystorePassword = project.extra["linkpointDebugKeystorePassword"] as String?
    val debugKeyAlias = project.extra["linkpointDebugKeyAlias"] as String?
    val debugKeyPassword = project.extra["linkpointDebugKeyPassword"] as String?

    val hasReleaseSigning = project.extra["linkpointHasReleaseSigning"] as Boolean
    val releaseKeystoreFile = project.extra["linkpointReleaseKeystoreFile"] as File?
    val releaseStorePassword = project.extra["linkpointReleaseStorePassword"] as String?
    val releaseKeyAlias = project.extra["linkpointReleaseKeyAlias"] as String?
    val releaseKeyPassword = project.extra["linkpointReleaseKeyPassword"] as String?

    signingConfigs {
        if (hasDebugSigning) {
            getByName("debug") {
                storeFile = debugKeystoreFile
                storePassword = debugKeystorePassword
                keyAlias = debugKeyAlias
                keyPassword = debugKeyPassword
            }
        }
        if (hasReleaseSigning) {
            create("release") {
                storeFile = releaseKeystoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    val supportedNdkAbis = setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
    val rawDebugAbis = providers.gradleProperty("linkpoint.debugAbis").orNull
    val explicitDebugAbis =
        if (rawDebugAbis == null) {
            null
        } else {
            val parsed =
                rawDebugAbis
                    .split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
            if (parsed.isEmpty()) {
                throw org.gradle.api.GradleException(
                    "linkpoint.debugAbis must specify at least one supported ABI " +
                        "(${supportedNdkAbis.sorted().joinToString(", ")}).",
                )
            }
            val invalid = parsed.filterNot { it in supportedNdkAbis }
            if (invalid.isNotEmpty()) {
                throw org.gradle.api.GradleException(
                    "Unsupported ABI(s) in linkpoint.debugAbis: ${invalid.joinToString(", ")}. " +
                        "Supported ABIs: ${supportedNdkAbis.sorted().joinToString(", ")}.",
                )
            }
            parsed
        }
    val injectedBuildAbi =
        providers
            .gradleProperty("android.injected.build.abi")
            .orNull
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    val debugAbis =
        explicitDebugAbis
            ?: if (injectedBuildAbi == null) {
                listOf("arm64-v8a", "x86_64")
            } else {
                emptyList()
            }
    val rawBenchmarkAbis = providers.gradleProperty("linkpoint.benchmarkAbis").orNull
    val explicitBenchmarkAbis =
        if (rawBenchmarkAbis == null) {
            null
        } else {
            val parsed =
                rawBenchmarkAbis
                    .split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
            if (parsed.isEmpty()) {
                throw org.gradle.api.GradleException(
                    "linkpoint.benchmarkAbis must specify at least one supported ABI " +
                        "(${supportedNdkAbis.sorted().joinToString(", ")}).",
                )
            }
            val invalid = parsed.filterNot { it in supportedNdkAbis }
            if (invalid.isNotEmpty()) {
                throw org.gradle.api.GradleException(
                    "Unsupported ABI(s) in linkpoint.benchmarkAbis: ${invalid.joinToString(", ")}. " +
                        "Supported ABIs: ${supportedNdkAbis.sorted().joinToString(", ")}.",
                )
            }
            parsed
        }
    val benchmarkAbis =
        explicitBenchmarkAbis
            ?: if (injectedBuildAbi == null) {
                listOf("arm64-v8a", "x86_64")
            } else {
                emptyList()
            }

    buildTypes {
        debug {
            // Debug / AI Studio builds carry the ingest key when it is
            // explicitly configured (-PdebugBugReportKey, BUG_REPORT_KEY env,
            // or .env) via post-compile manifest metadata (androidComponents
            // below) so emulator bug reports upload without mutating
            // BuildConfig or invalidating compilation caches. CI verify never
            // passes the secret, so CI-built debug artifacts stay blank, and
            // AutoBugReporter's test-runtime guard blocks remote uploads from
            // unit tests even when a key is configured locally.
            isPseudoLocalesEnabled = true
            if (debugAbis.isNotEmpty()) {
                ndk {
                    // Restrict debug/import native CMake (OpenJPEG, texcomp, voice APM) builds
                    // to modern 64-bit device & emulator ABIs by default instead of compiling
                    // all 4 NDK ABIs. Override with -Plinkpoint.debugAbis=<abi1,abi2>; Android
                    // Studio single-ABI deploys (android.injected.build.abi) pass through untouched.
                    //noinspection ChromeOsAbiSupport
                    abiFilters += debugAbis
                }
            }
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            // BUG_REPORT_KEY is stamped post-compile into merged manifest
            // metadata via androidComponents below so release BuildConfig and
            // Kotlin compilation outputs hit FROM-CACHE across verify/publish.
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
        if (!isImportBuild) {
            create("benchmark") {
                initWith(getByName("release"))
                signingConfig = signingConfigs.getByName("debug")
                matchingFallbacks += listOf("release")
                isDebuggable = false
                // Respect the repository no-R8 build policy (Dec 15, 2026 directive).
                isMinifyEnabled = false
                isShrinkResources = false
                ndk {
                    // Override release ARM-only ABIs so benchmark builds target
                    // arm64-v8a physical devices and x86_64 managed emulators by
                    // default; Android Studio single-ABI deploys
                    // (android.injected.build.abi) pass through untouched.
                    abiFilters.clear()
                    if (benchmarkAbis.isNotEmpty()) {
                        //noinspection ChromeOsAbiSupport
                        abiFilters += benchmarkAbis
                    }
                    // Override debugSymbolLevel = "FULL" inherited from release so
                    // benchmark builds skip full native symbol extraction.
                    debugSymbolLevel = "NONE"
                }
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
        dex {
            // Compress unminified classes*.dex inside the APK (saves ~69 MiB
            // while keeping isMinifyEnabled = false per the no-R8 policy).
            useLegacyPackaging = true
        }
        jniLibs {
            // Keep native .so libraries uncompressed for 16 KB ELF page alignment
            // (enforced by tools/ci/verify_apk_native_alignment.py).
            useLegacyPackaging = false
        }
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

    fun resolveConfiguredMaxTestForks(moduleProp: String): Int? {
        val raw =
            providers.gradleProperty(moduleProp).orNull
                ?: providers.gradleProperty("linkpoint.maxTestForks").orNull
                ?: return null
        val trimmed = raw.trim()
        val parsed =
            trimmed.toIntOrNull()
                ?: throw org.gradle.api.GradleException(
                    "Invalid integer value '$raw' for $moduleProp / linkpoint.maxTestForks.",
                )
        if (parsed < 1) {
            throw org.gradle.api.GradleException(
                "$moduleProp / linkpoint.maxTestForks must be >= 1, got $parsed.",
            )
        }
        return parsed
    }

    fun resolveConfiguredUnitTestTimeoutMinutes(defaultMinutes: Long = 15L): Long {
        val raw =
            providers.gradleProperty("linkpoint.unitTestTimeoutMinutes").orNull
                ?: return defaultMinutes
        val trimmed = raw.trim()
        val parsed =
            trimmed.toLongOrNull()
                ?: throw org.gradle.api.GradleException(
                    "Invalid integer value '$raw' for linkpoint.unitTestTimeoutMinutes.",
                )
        if (parsed < 1L) {
            throw org.gradle.api.GradleException(
                "linkpoint.unitTestTimeoutMinutes must be >= 1, got $parsed.",
            )
        }
        return parsed
    }

    // Keep Robolectric unit test workers inside an 8 GB container memory budget
    // alongside the Gradle (-Xmx5120m) and Kotlin (-Xmx4g) daemons (verified
    // 5.31 GiB testDebugUnitTest peak RSS / 5.42 GiB overall peak RSS vs 7.20 GiB
    // budget, 0 MiB swap). On <= 10 GiB containers, two parallel -Xmx2g
    // Robolectric workers exceeded 5.4 GiB RSS alone (6.81 GiB container cgroup
    // peak with swap thrashing). Default to 1 worker fork on memory-constrained
    // hosts (evaluated at execution time so host CPU/RAM values are not baked
    // into the configuration cache), cap larger hosts at defaultCap (2), and
    // allow explicit override via -Plinkpoint.appTestMaxParallelForks=<N> or
    // -Plinkpoint.maxTestForks=<N>. Metaspace cap raised 512m -> 1024m and
    // forkEvery=100 added 2026-12-20: at 4,889 tests / 797 app test files both
    // CI executors died with OutOfMemoryError: Metaspace (34 tests) because
    // Robolectric sandbox classloaders are cached for the life of the fork and
    // forkEvery was unset (never recycle). The cap is a ceiling, not an
    // allocation; forkEvery bounds retained class metadata regardless of suite
    // growth. Heap stays 1536m (no heap OOM observed). RSS figures above predate
    // the cap raise and should be re-measured with verify_gradle_memory_budget.
    val appTestDefaultMaxForksCap = 2
    val configuredAppTestMaxParallelForks = resolveConfiguredMaxTestForks("linkpoint.appTestMaxParallelForks")
    val appUnitTestTimeoutMinutes = resolveConfiguredUnitTestTimeoutMinutes()
    val appTestMaxHeapSize =
        providers
            .gradleProperty("linkpoint.appTestMaxHeapSize")
            .orNull
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: "1536m"

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
        unitTests.all { test ->
            test.enabled = hasAppTestSources
            test.exclude("**/*BenchmarkTest.class")
            test.maxHeapSize = appTestMaxHeapSize
            test.forkEvery = 100
            test.timeout.set(Duration.ofMinutes(appUnitTestTimeoutMinutes))
            val defaultCap = appTestDefaultMaxForksCap
            if (configuredAppTestMaxParallelForks != null) {
                test.maxParallelForks = configuredAppTestMaxParallelForks
            } else {
                test.doFirst(
                    org.gradle.api.Action<Task> {
                        val containerTotalMemoryBytes =
                            (ManagementFactory.getOperatingSystemMXBean() as? OperatingSystemMXBean)
                                ?.totalMemorySize
                                ?: 0L
                        val isMemoryConstrainedHost =
                            containerTotalMemoryBytes in 1L..(10L * 1024L * 1024L * 1024L)
                        (this as Test).maxParallelForks =
                            if (isMemoryConstrainedHost) {
                                1
                            } else {
                                (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, defaultCap)
                            }
                    },
                )
            }
            test.jvmArgs(
                "-XX:MaxMetaspaceSize=1024m",
                "-XX:+UseG1GC",
                "-XX:SoftRefLRUPolicyMSPerMB=50",
            )
            prepareRobolectricDependencies?.let { robolectricTask ->
                test.dependsOn(robolectricTask)
                test.jvmArgumentProviders.add(
                    RobolectricOfflineArgProvider(
                        robolectricTask.map { it.destinationDir },
                    ),
                )
            }
            test.testLogging {
                events(TestLogEvent.FAILED, TestLogEvent.SKIPPED)
                exceptionFormat = TestExceptionFormat.FULL
                showExceptions = true
                showCauses = true
                showStackTraces = true
            }
        }
        if (hasAndroidTestSources) {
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

if (isImportBuild) {
    tasks.matching { it.name.startsWith("lint") }.configureEach {
        enabled = false
    }
}

abstract class LintAnalysisLimiter : BuildService<BuildServiceParameters.None>

val lintAnalysisLimiter =
    gradle.sharedServices.registrations.findByName("appLintAnalysisLimiter")?.service
        ?: gradle.sharedServices.registerIfAbsent("appLintAnalysisLimiter", LintAnalysisLimiter::class.java) {
            maxParallelUsages.set(1)
        }

tasks.matching { it.name.startsWith("lintAnalyze") || it.name.startsWith("lintReport") }.configureEach {
    usesService(lintAnalysisLimiter)
}

// Serialize :app Kotlin compilations (debug / benchmark / release / unit-test /
// androidTest variants). Publish #635 instrumentation ran compileDebugKotlin and
// compileBenchmarkKotlin in parallel (org.gradle.parallel=true) and both died with
// Kotlin daemon OutOfMemoryError: Java heap space at -Xmx4g, while the same
// compileDebugKotlin alone in the unit job succeeded. One compile at a time keeps
// the daemon heap budget in gradle.properties valid without raising it.
abstract class KotlinCompileLimiter : BuildService<BuildServiceParameters.None>

val kotlinCompileLimiter =
    gradle.sharedServices.registerIfAbsent("appKotlinCompileLimiter", KotlinCompileLimiter::class.java) {
        maxParallelUsages.set(1)
    }

tasks.matching { it.name.startsWith("compile") && it.name.endsWith("Kotlin") }.configureEach {
    usesService(kotlinCompileLimiter)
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
                Regex("android:versionCode=\"[^\"]*\""),
                "android:versionCode=\"$code\"",
            )
        manifest =
            manifest.replace(
                Regex("android:versionName=\"[^\"]*\""),
                Regex.escapeReplacement("android:versionName=\"$name\""),
            )
        val outFile = updatedManifest.get().asFile
        outFile.parentFile?.mkdirs()
        outFile.writeText(manifest, Charsets.UTF_8)
    }
}

@org.gradle.work.DisableCachingByDefault(
    because = "Stamps optional BUG_REPORT_KEY secret into the merged manifest; outputs must not enter shared Gradle build caches.",
)
abstract class StampManifestBugReportKeyTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val mergedManifest: RegularFileProperty

    @get:OutputFile
    abstract val updatedManifest: RegularFileProperty

    @get:Input
    abstract val bugReportKey: Property<String>

    @TaskAction
    fun stamp() {
        val key = normalizeBugReportKey(bugReportKey.get())
        var manifest = mergedManifest.get().asFile.readText(Charsets.UTF_8)
        manifest =
            manifest.replace(
                Regex(
                    """\s*<meta-data\b[^>]*android:name="app\.linkpoint\.viewer\.BUG_REPORT_KEY"[^>]*/>""",
                ),
                "",
            )
        if (key.isNotEmpty()) {
            val closingTag = "</application>"
            val insertIdx = manifest.lastIndexOf(closingTag)
            check(insertIdx >= 0) {
                "Merged manifest is missing $closingTag closing tag"
            }
            val escapedKey = escapeXmlAttribute(key)
            val metaDataElement =
                "\n        <meta-data\n" +
                    "            android:name=\"app.linkpoint.viewer.BUG_REPORT_KEY\"\n" +
                    "            android:value=\"$escapedKey\" />\n    "
            manifest =
                buildString(manifest.length + metaDataElement.length) {
                    append(manifest, 0, insertIdx)
                    append(metaDataElement)
                    append(manifest, insertIdx, manifest.length)
                }
        }
        val outFile = updatedManifest.get().asFile
        outFile.parentFile?.mkdirs()
        outFile.writeText(manifest, Charsets.UTF_8)
    }

    companion object {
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

        fun normalizeBugReportKey(raw: String?): String {
            val trimmed = raw?.trim().orEmpty()
            return if (trimmed == "BUG_REPORT_KEY_DEFAULT_VALUE") "" else trimmed
        }

        fun escapeXmlAttribute(value: String): String = buildString(value.length) {
            for (ch in value) {
                when (ch) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\'' -> append("&apos;")
                    '\r' -> append("&#13;")
                    '\n' -> append("&#10;")
                    '\t' -> append("&#9;")
                    else -> append(ch)
                }
            }
        }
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
val dotEnvBugReportKey =
    providers
        .fileContents(rootProject.layout.projectDirectory.file(".env"))
        .asText
        .orElse(providers.fileContents(layout.projectDirectory.file(".env")).asText)
        .map { StampManifestBugReportKeyTask.readDotEnvValue(it, "BUG_REPORT_KEY").orEmpty() }
        .filter { it.isNotBlank() }
val debugBugReportKeyProvider =
    providers
        .gradleProperty("debugBugReportKey")
        .filter { it.isNotBlank() }
        .orElse(providers.environmentVariable("BUG_REPORT_KEY").filter { it.isNotBlank() })
        .orElse(dotEnvBugReportKey)
        .orElse("")
        .map(StampManifestBugReportKeyTask::normalizeBugReportKey)
val releaseBugReportKeyProvider =
    providers
        .gradleProperty("bugReportKey")
        .filter { it.isNotBlank() }
        .orElse(providers.environmentVariable("BUG_REPORT_KEY").filter { it.isNotBlank() })
        .orElse(dotEnvBugReportKey)
        .orElse("")
        .map(StampManifestBugReportKeyTask::normalizeBugReportKey)

androidComponents {
    onVariants { variant ->
        val schemaTaskName =
            "generate${variant.name.replaceFirstChar { it.uppercaseChar() }}AppFunctionsSchema"
        val schemaTask =
            tasks.register<GenerateAppFunctionsSchemaTask>(schemaTaskName) {
                group = "build"
                description = "Generates Android 17 platform AppFunctions XML schema asset from McpCatalog.TOOLS."
                generatorClasspath.from(appFunctionsGeneratorClasspath)
                mainClassName.set("app.linkpoint.core.mcp.McpAppFunctionsSchemaGeneratorCli")
                assetFileName.set("app_functions_v2.xml")
            }
        variant.sources.assets?.addGeneratedSourceDirectory(
            schemaTask,
            GenerateAppFunctionsSchemaTask::outputAssetsDir,
        )
    }
    if (compileFilamentMaterials != null) {
        onVariants { variant ->
            val stageTaskName =
                "stage${variant.name.replaceFirstChar { it.uppercaseChar() }}FilamentMaterialsAssets"
            val stageTask =
                tasks.register<StageFilamentMaterialsAssetsTask>(stageTaskName) {
                    compiledMaterialsDir.set(compileFilamentMaterials.flatMap { it.outputDir })
                }
            variant.sources.assets?.addGeneratedSourceDirectory(
                stageTask,
                StageFilamentMaterialsAssetsTask::outputAssetsDir,
            )
        }
    }
    onVariants(selector().withBuildType("debug")) { variant ->
        val keyTaskName = "stamp${variant.name.replaceFirstChar { it.uppercaseChar() }}ManifestBugReportKey"
        val keyTask =
            tasks.register<StampManifestBugReportKeyTask>(keyTaskName) {
                bugReportKey.set(debugBugReportKeyProvider)
            }
        variant.artifacts
            .use(keyTask)
            .wiredWithFiles(
                StampManifestBugReportKeyTask::mergedManifest,
                StampManifestBugReportKeyTask::updatedManifest,
            ).toTransform(com.android.build.api.artifact.SingleArtifact.MERGED_MANIFEST)
    }
    onVariants(selector().withBuildType("release")) { variant ->
        // Release ships ARM ABIs only (see release abiFilters above), but
        // abiFilters alone can retain prebuilt x86/x86_64 .so files from
        // dependency AARs (Filament, WebRTC, ML Kit translate): the shipped
        // 2.0.492 APK carried 89.7 MB of x86+x86_64 libs. Exclude them at
        // packaging time for the release variant only, so debug/benchmark
        // x86_64 emulator builds keep their native libraries. Harmless if
        // abiFilters already filtered them (patterns match nothing).
        variant.packaging.jniLibs.excludes.addAll(
            "**/x86/*.so",
            "**/x86_64/*.so",
            "lib/x86/**",
            "lib/x86_64/**",
        )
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
        val keyTaskName = "stamp${variant.name.replaceFirstChar { it.uppercaseChar() }}ManifestBugReportKey"
        val keyTask =
            tasks.register<StampManifestBugReportKeyTask>(keyTaskName) {
                bugReportKey.set(releaseBugReportKeyProvider)
            }
        variant.artifacts
            .use(keyTask)
            .wiredWithFiles(
                StampManifestBugReportKeyTask::mergedManifest,
                StampManifestBugReportKeyTask::updatedManifest,
            ).toTransform(com.android.build.api.artifact.SingleArtifact.MERGED_MANIFEST)
    }
}

dependencies {
    implementation(project(":core"))
    add("appFunctionsGeneratorClasspath", project(":core"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons.extended)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core)
    implementation(libs.androidx.appsearch)
    implementation(libs.androidx.appsearch.platform.storage)
    implementation(libs.androidx.appsearch.local.storage)
    annotationProcessor(libs.androidx.appsearch.compiler)
    implementation(libs.androidx.core.telecom)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.webkit)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.window)
    implementation(libs.androidx.profileinstaller)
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
    implementation(libs.mlkit.smart.reply)
    implementation(libs.mlkit.genai.summarization)
    implementation(libs.mlkit.pose.detection)
    implementation(libs.mlkit.text.recognition)
    implementation(libs.mediapipe.tasks.vision)
    implementation(libs.camerax.core)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.view)
    implementation(libs.zxing.core)
    implementation(libs.play.services.code.scanner)
    implementation(libs.play.services.wearable)
    if (hasAnyUnitTestSources) {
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
        "robolectricSdk"(libs.robolectric.android.all)
    }
    if (hasAnyUnitTestSources || hasAndroidTestSources) {
        debugImplementation(platform(libs.compose.bom))
        debugImplementation(libs.compose.ui.test.manifest)
    }
    if (hasAndroidTestSources) {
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

composeCompiler {
    stabilityConfigurationFiles.add(
        rootProject.layout.projectDirectory.file("compose_stability.conf"),
    )
    if (providers.gradleProperty("linkpoint.composeMetrics").orNull?.toBoolean() == true) {
        val composeCompilerOut = layout.buildDirectory.dir("compose_compiler")
        reportsDestination.set(composeCompilerOut)
        metricsDestination.set(composeCompilerOut)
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
            "muted",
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
            "onok",
            "err",
            "onerr",
            "warn",
            "onwarn",
            "sky1",
            "sky2",
            "gnd",
            "gnd2",
        )

    private val navChromeAliases =
        mapOf(
            "POLISHED" to "BOTTOM_DOCK",
            "ORBITAL" to "ORBITAL_HUD",
            "STARGATE" to "STARGATE_COMMAND",
            "WINAMP" to "WINAMP_CLASSIC",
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

    private val validShadowPolicies = setOf("NONE", "BEVEL", "ELEVATED")

    private val validFontTokens =
        setOf(
            "ANTONIO",
            "NUNITO_SANS",
            "JOST",
            "SOURCE_SERIF_4",
            "SHARE_TECH_MONO",
            "JETBRAINS_MONO",
            "INTER",
            "OPEN_SANS",
            "SANS_SERIF",
            "SERIF",
            "MONOSPACE",
        )

    @Suppress("UNCHECKED_CAST")
    fun render(
        snapshotFile: java.io.File,
        onWarning: (String) -> Unit = {},
    ): Map<String, String> {
        val parsed = groovy.json.JsonSlurper().parse(snapshotFile) as Map<String, Any?>
        val layouts = parsed["layouts"] as List<Map<String, Any?>>
        val palettes = parsed["palettes"] as List<Map<String, Any?>>
        val layoutAliases = parsed["layoutAliases"] as Map<String, String>
        val paletteAliases = parsed["paletteAliases"] as Map<String, String>

        return mapOf(
            "GeneratedCanonicalLayoutPacks.kt" to renderLayoutPacks(layouts, layoutAliases, onWarning),
            "GeneratedCanonicalPalettes.kt" to renderPalettes(palettes, paletteAliases),
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun renderLayoutPacks(
        layouts: List<Map<String, Any?>>,
        aliases: Map<String, String>,
        onWarning: (String) -> Unit,
    ): String = buildString {
        appendLine(
            "// AUTO-GENERATED by :app:generateDesignTokens from " +
                "app/src/main/design-tokens/canonical-tokens.json.",
        )
        appendLine("// Do not edit by hand. Run `./gradlew :app:generateDesignTokens` to regenerate.")
        appendLine("package app.linkpoint.viewer.theme")
        appendLine()
        appendLine("import androidx.compose.ui.unit.dp")
        appendLine()
        appendLine("/** Immutable canonical layout packs generated from linkpoint-design layouts.js. */")
        appendLine("object CanonicalLayoutPacks {")
        for (layout in layouts) {
            val constName = layout["constName"] as String
            val androidKey = escapeKotlinString(layout["androidKey"] as String)
            val name = escapeKotlinString(layout["name"] as String)
            val subtitle = escapeKotlinString(layout["subtitle"] as String)
            val rawNavChrome = layout["navChrome"] as String
            val remappedNavChrome = navChromeAliases[rawNavChrome]
            if (remappedNavChrome != null) {
                onWarning(
                    "[generateDesignTokens] Layout '$constName' (androidKey='$androidKey') uses legacy " +
                        "navChrome alias '$rawNavChrome'; remapping to '$remappedNavChrome'. " +
                        "Re-export canonical-tokens.json from linkpoint-design to remove this warning.",
                )
            }
            val navChrome = remappedNavChrome ?: rawNavChrome
            val cornerSmall = formatDp(layout["cornerSmallDp"] as Number)
            val cornerMedium = formatDp(layout["cornerMediumDp"] as Number)
            val cornerLarge = formatDp(layout["cornerLargeDp"] as Number)
            val navRadius = layout["navIndicatorRadiusDp"] as Map<String, Any?>
            val navTopStart = formatDp(navRadius["topStart"] as Number)
            val navTopEnd = formatDp(navRadius["topEnd"] as Number)
            val navBottomEnd = formatDp(navRadius["bottomEnd"] as Number)
            val navBottomStart = formatDp(navRadius["bottomStart"] as Number)
            val borderWidth = formatDp(layout["borderWidthDp"] as Number)
            val useVoidBackground = layout["useVoidBackground"] as Boolean
            val uppercaseHeaders = layout["uppercaseHeaders"] as Boolean
            val displayFontToken = layout["displayFontToken"] as? String
            require(!displayFontToken.isNullOrBlank()) {
                "Missing required 'displayFontToken' on layout '$constName' (androidKey='$androidKey') in " +
                    "canonical-tokens.json. Expected one of ${validFontTokens.joinToString(", ")}. " +
                    "Update linkpoint-design/scripts/export-android-tokens.mjs and re-export canonical-tokens.json."
            }
            require(displayFontToken in validFontTokens) {
                "Invalid 'displayFontToken' '$displayFontToken' on layout '$constName' (androidKey='$androidKey') in " +
                    "canonical-tokens.json; expected one of ${validFontTokens.joinToString(", ")}."
            }
            val bodyFontToken = layout["bodyFontToken"] as? String
            require(!bodyFontToken.isNullOrBlank()) {
                "Missing required 'bodyFontToken' on layout '$constName' (androidKey='$androidKey') in " +
                    "canonical-tokens.json. Expected one of ${validFontTokens.joinToString(", ")}. " +
                    "Update linkpoint-design/scripts/export-android-tokens.mjs and re-export canonical-tokens.json."
            }
            require(bodyFontToken in validFontTokens) {
                "Invalid 'bodyFontToken' '$bodyFontToken' on layout '$constName' (androidKey='$androidKey') in " +
                    "canonical-tokens.json; expected one of ${validFontTokens.joinToString(", ")}."
            }
            val spacingUnit = formatDp(layout["spacingUnitDp"] as Number)
            val headerLetterSpacing = formatFloat(layout["headerLetterSpacing"] as Number)
            val cornerProfile = layout["cornerProfile"] as String
            val densityProfile = layout["densityProfile"] as String
            val motionProfile = layout["motionProfile"] as String
            val rawShadowPolicy = layout["shadowPolicy"] as? String
            require(!rawShadowPolicy.isNullOrBlank()) {
                "Missing required 'shadowPolicy' on layout '$constName' (androidKey='$androidKey') in " +
                    "canonical-tokens.json. Expected one of ${validShadowPolicies.joinToString(", ")}. " +
                    "Update linkpoint-design/scripts/export-android-tokens.mjs to emit 'shadowPolicy' from " +
                    "docs/layout-variations.json and re-export canonical-tokens.json."
            }
            val shadowPolicy = rawShadowPolicy
            require(shadowPolicy in validShadowPolicies) {
                "Invalid 'shadowPolicy' '$shadowPolicy' on layout '$constName' (androidKey='$androidKey') in " +
                    "canonical-tokens.json; expected one of ${validShadowPolicies.joinToString(", ")} " +
                    "(uppercased from linkpoint-design/docs/layout-variations.json)."
            }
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
            appendLine("        navIndicatorRadius = NavIndicatorRadius(")
            appendLine("            topStart = $navTopStart,")
            appendLine("            topEnd = $navTopEnd,")
            appendLine("            bottomEnd = $navBottomEnd,")
            appendLine("            bottomStart = $navBottomStart,")
            appendLine("        ),")
            appendLine("        borderWidth = $borderWidth,")
            appendLine("        useVoidBackground = $useVoidBackground,")
            appendLine("        uppercaseHeaders = $uppercaseHeaders,")
            appendLine("        displayFontFamily = PackFontRegistry.$displayFontToken,")
            appendLine("        bodyFontFamily = PackFontRegistry.$bodyFontToken,")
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

    private fun paletteFactoryName(androidKey: String): String {
        val pascal =
            androidKey
                .split(Regex("[^A-Za-z0-9]+"))
                .filter { it.isNotEmpty() }
                .joinToString("") { part ->
                    part.replaceFirstChar { ch -> ch.uppercaseChar() }
                }
        require(pascal.isNotEmpty()) { "Cannot derive palette factory name from '$androidKey'" }
        return "palette$pascal"
    }

    @Suppress("UNCHECKED_CAST")
    private fun renderPalettes(
        palettes: List<Map<String, Any?>>,
        aliases: Map<String, String>,
    ): String = buildString {
        val factoryNames = LinkedHashMap<String, String>(palettes.size)
        val seenFactoryNames = HashSet<String>(palettes.size)
        for (palette in palettes) {
            val rawKey = palette["androidKey"] as String
            val fnName = paletteFactoryName(rawKey)
            require(seenFactoryNames.add(fnName)) {
                "Duplicate palette factory name '$fnName' for key '$rawKey'"
            }
            factoryNames[rawKey] = fnName
        }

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
            val rawKey = palette["androidKey"] as String
            appendLine("        ${factoryNames.getValue(rawKey)}(),")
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

        for (palette in palettes) {
            val rawKey = palette["androidKey"] as String
            val fnName = factoryNames.getValue(rawKey)
            val androidKey = escapeKotlinString(rawKey)
            val name = escapeKotlinString(palette["name"] as String)
            val light = palette["light"] as Boolean
            val note = escapeKotlinString(palette["note"] as String)
            val colors = palette["colors"] as Map<String, String>
            val surfaceTokens = palette["surfaceTokens"] as Map<String, String>
            val effects = palette["effects"] as? Map<String, Any?>

            appendLine()
            appendLine("private fun $fnName(): PaletteDef =")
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
            appendLine("        )")
        }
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
        val rendered = DesignTokenCodegen.render(snapshotFile.get().asFile) { warning ->
            logger.warn(warning)
        }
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
        val expected = DesignTokenCodegen.render(snapshotFile.get().asFile) { warning ->
            logger.warn(warning)
        }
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

abstract class CompilerVersionValueSource
@javax.inject.Inject
constructor(
    private val execOperations: org.gradle.process.ExecOperations,
) : org.gradle.api.provider.ValueSource<String, CompilerVersionValueSource.Parameters> {
    interface Parameters : org.gradle.api.provider.ValueSourceParameters {
        val executable: org.gradle.api.provider.Property<String>
    }

    override fun obtain(): String {
        val executable = parameters.executable.orNull?.trim().orEmpty()
        if (executable.isEmpty()) return "unknown"
        val stdout = ByteArrayOutputStream()
        val stderr = ByteArrayOutputStream()
        return try {
            execOperations.exec {
                commandLine(executable, "--version")
                isIgnoreExitValue = true
                standardOutput = stdout
                errorOutput = stderr
            }
            val output = stdout.toString(Charsets.UTF_8).ifBlank { stderr.toString(Charsets.UTF_8) }
            output
                .lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() }
                ?: "unknown"
        } catch (_: Exception) {
            "unavailable"
        }
    }
}

interface CompileVorbisObjectParams : org.gradle.workers.WorkParameters {
    val cCompiler: org.gradle.api.provider.Property<String>
    val includeDirs: org.gradle.api.provider.ListProperty<String>
    val sourceFile: org.gradle.api.file.RegularFileProperty
    val objectFile: org.gradle.api.file.RegularFileProperty
}

abstract class CompileVorbisObjectWorkAction
@javax.inject.Inject
constructor(
    private val execOperations: org.gradle.process.ExecOperations,
) : org.gradle.workers.WorkAction<CompileVorbisObjectParams> {
    override fun execute() {
        val cc = parameters.cCompiler.get()
        val cFile = parameters.sourceFile.get().asFile
        val objFile = parameters.objectFile.get().asFile
        objFile.delete()
        val cmd = mutableListOf(cc, "-O2", "-fvisibility=hidden", "-c")
        parameters.includeDirs.get().forEach { cmd.add("-I$it") }
        cmd.add(cFile.absolutePath)
        cmd.add("-o")
        cmd.add(objFile.absolutePath)
        val cResult =
            try {
                execOperations.exec {
                    commandLine(cmd)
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
                "Failed to compile ${cFile.name} with '$cc' (exit code ${cResult.exitValue}).",
            )
        }
    }
}

@org.gradle.api.tasks.CacheableTask
abstract class CompileNativeOpenJpegHostTask
@javax.inject.Inject
constructor(
    private val execOperations: org.gradle.process.ExecOperations,
) : org.gradle.api.DefaultTask() {
    @get:org.gradle.api.tasks.InputDirectory
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val openjpegDir: org.gradle.api.file.DirectoryProperty

    @get:org.gradle.api.tasks.Input
    abstract val cCompilerExecutable: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.Input
    abstract val cCompilerVersion: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.Input
    abstract val hostOsName: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.Input
    abstract val hostOsArch: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.OutputFile
    abstract val objectFile: org.gradle.api.file.RegularFileProperty

    @org.gradle.api.tasks.TaskAction
    fun compileOpenJpeg() {
        val opjDir = openjpegDir.get().asFile
        val cc = cCompilerExecutable.get()
        val cFile = opjDir.resolve("openjp2_amalgam.c")
        val objFile = objectFile.get().asFile
        objFile.parentFile?.mkdirs()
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
                "Failed to compile OpenJPEG source '${cFile.name}' with '$cc' (exit code ${cResult.exitValue}).",
            )
        }
    }
}

@org.gradle.api.tasks.CacheableTask
abstract class CompileNativeVorbisHostTask
@javax.inject.Inject
constructor(
    private val workerExecutor: org.gradle.workers.WorkerExecutor,
) : org.gradle.api.DefaultTask() {
    @get:org.gradle.api.tasks.InputDirectory
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val oggDir: org.gradle.api.file.DirectoryProperty

    @get:org.gradle.api.tasks.InputDirectory
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val vorbisDir: org.gradle.api.file.DirectoryProperty

    @get:org.gradle.api.tasks.Input
    abstract val cCompilerExecutable: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.Input
    abstract val cCompilerVersion: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.Input
    abstract val hostOsName: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.Input
    abstract val hostOsArch: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.OutputFile
    abstract val oggObjectFile: org.gradle.api.file.RegularFileProperty

    @get:org.gradle.api.tasks.OutputFile
    abstract val vorbisObjectFile: org.gradle.api.file.RegularFileProperty

    @org.gradle.api.tasks.TaskAction
    fun compileVorbis() {
        val ogg = oggDir.get().asFile
        val vorbis = vorbisDir.get().asFile
        val cc = cCompilerExecutable.get()
        val oggObj = oggObjectFile.get().asFile
        val vorbisObj = vorbisObjectFile.get().asFile
        oggObj.parentFile?.mkdirs()
        vorbisObj.parentFile?.mkdirs()

        val workQueue = workerExecutor.noIsolation()
        workQueue.submit(CompileVorbisObjectWorkAction::class.java) {
            cCompiler.set(cc)
            includeDirs.set(listOf(ogg.absolutePath))
            sourceFile.set(ogg.resolve("ogg_amalgam.c"))
            objectFile.set(oggObj)
        }
        workQueue.submit(CompileVorbisObjectWorkAction::class.java) {
            cCompiler.set(cc)
            includeDirs.set(listOf(ogg.absolutePath, vorbis.absolutePath))
            sourceFile.set(vorbis.resolve("vorbis_amalgam.c"))
            objectFile.set(vorbisObj)
        }
        workQueue.await()
    }
}

@org.gradle.api.tasks.CacheableTask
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

    @get:org.gradle.api.tasks.Input
    abstract val compilerVersion: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.Input
    abstract val hostOsName: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.Input
    abstract val hostOsArch: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.Internal
    abstract val outputDir: org.gradle.api.file.DirectoryProperty

    @get:org.gradle.api.tasks.OutputFile
    abstract val resultFile: org.gradle.api.file.RegularFileProperty

    @org.gradle.api.tasks.TaskAction
    fun runNativeTests() {
        val header = headerFile.get().asFile
        val source = sourceFile.get().asFile
        val testSource = testSourceFile.get().asFile
        val compiler = compilerExecutable.get()
        val outDir = outputDir.get().asFile
        val marker = resultFile.get().asFile
        marker.delete()
        outDir.mkdirs()

        val binaryName =
            if (hostOsName.get().lowercase().contains("win")) {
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

        marker.parentFile?.mkdirs()
        marker.writeText(
            "PASSED\nos=${hostOsName.get()}\narch=${hostOsArch.get()}\ncompiler=${compilerVersion.get()}\n",
            Charsets.UTF_8,
        )
    }
}

@org.gradle.api.tasks.CacheableTask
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

    @get:org.gradle.api.tasks.InputFile
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val openjpegObjectFile: org.gradle.api.file.RegularFileProperty

    @get:org.gradle.api.tasks.InputDirectory
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val corpusDir: org.gradle.api.file.DirectoryProperty

    @get:org.gradle.api.tasks.Input
    abstract val cxxCompilerExecutable: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.Input
    abstract val cxxCompilerVersion: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.Input
    abstract val hostOsName: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.Input
    abstract val hostOsArch: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.Internal
    abstract val outputDir: org.gradle.api.file.DirectoryProperty

    @get:org.gradle.api.tasks.OutputFile
    abstract val resultFile: org.gradle.api.file.RegularFileProperty

    @org.gradle.api.tasks.TaskAction
    fun runNativeTests() {
        val header = headerFile.get().asFile
        val source = sourceFile.get().asFile
        val testSource = testSourceFile.get().asFile
        val opjDir = openjpegDir.get().asFile
        val opjObj = openjpegObjectFile.get().asFile
        val corpus = corpusDir.get().asFile
        val cxx = cxxCompilerExecutable.get()
        val outDir = outputDir.get().asFile
        val marker = resultFile.get().asFile
        marker.delete()
        outDir.mkdirs()

        val isWindows = hostOsName.get().lowercase().contains("win")
        val binary = outDir.resolve(if (isWindows) "linkpoint_j2k_test.exe" else "linkpoint_j2k_test")
        binary.delete()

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
                opjObj.absolutePath,
                "-o",
                binary.absolutePath,
            )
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

        marker.parentFile?.mkdirs()
        marker.writeText(
            "PASSED\nos=${hostOsName.get()}\narch=${hostOsArch.get()}\n" +
                "cxx=${cxxCompilerVersion.get()}\n",
            Charsets.UTF_8,
        )
    }
}

@org.gradle.api.tasks.CacheableTask
abstract class TestNativeVorbisTask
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
    abstract val oggDir: org.gradle.api.file.DirectoryProperty

    @get:org.gradle.api.tasks.InputDirectory
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val vorbisDir: org.gradle.api.file.DirectoryProperty

    @get:org.gradle.api.tasks.InputFile
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val oggObjectFile: org.gradle.api.file.RegularFileProperty

    @get:org.gradle.api.tasks.InputFile
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val vorbisObjectFile: org.gradle.api.file.RegularFileProperty

    @get:org.gradle.api.tasks.Input
    abstract val cxxCompilerExecutable: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.Input
    abstract val cxxCompilerVersion: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.Input
    abstract val hostOsName: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.Input
    abstract val hostOsArch: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.Internal
    abstract val outputDir: org.gradle.api.file.DirectoryProperty

    @get:org.gradle.api.tasks.OutputFile
    abstract val resultFile: org.gradle.api.file.RegularFileProperty

    @org.gradle.api.tasks.TaskAction
    fun runNativeTests() {
        val header = headerFile.get().asFile
        val source = sourceFile.get().asFile
        val testSource = testSourceFile.get().asFile
        val ogg = oggDir.get().asFile
        val vorbis = vorbisDir.get().asFile
        val oggObj = oggObjectFile.get().asFile
        val vorbisObj = vorbisObjectFile.get().asFile
        val cxx = cxxCompilerExecutable.get()
        val outDir = outputDir.get().asFile
        val marker = resultFile.get().asFile
        marker.delete()
        outDir.mkdirs()

        val isWindows = hostOsName.get().lowercase().contains("win")
        val binary = outDir.resolve(if (isWindows) "linkpoint_vorbis_test.exe" else "linkpoint_vorbis_test")
        binary.delete()

        val linkCmd =
            mutableListOf(
                cxx,
                "-std=c++17",
                "-O2",
                "-Wall",
                "-Wextra",
                "-I${header.parentFile.absolutePath}",
                "-I${ogg.absolutePath}",
                "-I${vorbis.absolutePath}",
                source.absolutePath,
                testSource.absolutePath,
                oggObj.absolutePath,
                vorbisObj.absolutePath,
                "-o",
                binary.absolutePath,
            )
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
                "Failed to compile linkpoint_vorbis_test with '$cxx' (exit code ${compileResult.exitValue}).",
            )
        }

        val testResult =
            execOperations.exec {
                commandLine(binary.absolutePath)
                isIgnoreExitValue = true
            }
        if (testResult.exitValue != 0) {
            throw org.gradle.api.GradleException(
                "linkpoint_vorbis_test failed (exit code ${testResult.exitValue}).",
            )
        }

        marker.parentFile?.mkdirs()
        marker.writeText(
            "PASSED\nos=${hostOsName.get()}\narch=${hostOsArch.get()}\n" +
                "cxx=${cxxCompilerVersion.get()}\n",
            Charsets.UTF_8,
        )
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
    if (!isImportBuild) {
        tasks.register<GenerateDesignTokensTask>("generateDesignTokens") {
            group = "design tokens"
            description =
                "Generates immutable Kotlin canonical layout pack and palette catalogs " +
                "from canonical-tokens.json."
            snapshotFile.set(canonicalTokensSnapshot)
            layoutPacksOutputFile.set(generatedLayoutPacksKt)
            palettesOutputFile.set(generatedPalettesKt)
        }
    } else {
        null
    }

val verifyDesignTokensParity =
    if (!isImportBuild) {
        tasks.register<VerifyDesignTokensParityTask>("verifyDesignTokensParity") {
            group = "verification"
            description = "Verifies checked-in generated design token Kotlin catalogs match canonical-tokens.json."
            snapshotFile.set(canonicalTokensSnapshot)
            layoutPacksFile.set(generatedLayoutPacksKt)
            palettesFile.set(generatedPalettesKt)
            reportFile.set(layout.buildDirectory.file("reports/design-tokens-parity.txt"))
            generateDesignTokens?.let { mustRunAfter(it) }
        }
    } else {
        null
    }

val hostOsNameProvider = providers.systemProperty("os.name").orElse("unknown")
val hostOsArchProvider = providers.systemProperty("os.arch").orElse("unknown")
val hostCCompilerProvider =
    providers
        .environmentVariable("CC")
        .map { it.trim().ifEmpty { "cc" } }
        .orElse("cc")
val hostCxxCompilerProvider =
    providers
        .environmentVariable("CXX")
        .map { it.trim().ifEmpty { "c++" } }
        .orElse("c++")
val hostCCompilerVersionProvider =
    providers.of(CompilerVersionValueSource::class) {
        parameters.executable.set(hostCCompilerProvider)
    }
val hostCxxCompilerVersionProvider =
    providers.of(CompilerVersionValueSource::class) {
        parameters.executable.set(hostCxxCompilerProvider)
    }

val testNativeTexcomp =
    if (hasNativeTexcompTestSource) {
        tasks.register<TestNativeTexcompTask>("testNativeTexcomp") {
            group = "verification"
            description = "Compiles and runs host C++17 tests for linkpoint_texcomp using CXX or c++."
            headerFile.set(layout.projectDirectory.file("src/main/cpp/linkpoint_texcomp.h"))
            sourceFile.set(layout.projectDirectory.file("src/main/cpp/linkpoint_texcomp.cpp"))
            testSourceFile.set(nativeTexcompTestSource)
            compilerExecutable.set(hostCxxCompilerProvider)
            compilerVersion.set(hostCxxCompilerVersionProvider)
            hostOsName.set(hostOsNameProvider)
            hostOsArch.set(hostOsArchProvider)
            outputDir.set(layout.buildDirectory.dir("native-tests/texcomp"))
            resultFile.set(layout.buildDirectory.file("native-tests/texcomp/test-passed.txt"))
        }
    } else {
        null
    }

val compileNativeOpenJpegHost =
    if (hasNativeJ2kTestSource) {
        tasks.register<CompileNativeOpenJpegHostTask>("compileNativeOpenJpegHost") {
            group = "verification"
            description = "Compiles host OpenJPEG amalgamated C object for linkpoint_j2k tests using CC or cc."
            openjpegDir.set(layout.projectDirectory.dir("src/main/cpp/third_party/openjpeg"))
            cCompilerExecutable.set(hostCCompilerProvider)
            cCompilerVersion.set(hostCCompilerVersionProvider)
            hostOsName.set(hostOsNameProvider)
            hostOsArch.set(hostOsArchProvider)
            objectFile.set(layout.buildDirectory.file("native-tests/j2k-obj/openjp2_amalgam.o"))
        }
    } else {
        null
    }

val testNativeJ2k =
    if (hasNativeJ2kTestSource && compileNativeOpenJpegHost != null) {
        tasks.register<TestNativeJ2kTask>("testNativeJ2k") {
            group = "verification"
            description = "Compiles and runs host C++17 OpenJPEG decoder tests for linkpoint_j2k using CC/cc and CXX/c++."
            headerFile.set(layout.projectDirectory.file("src/main/cpp/linkpoint_j2k.h"))
            sourceFile.set(layout.projectDirectory.file("src/main/cpp/linkpoint_j2k.cpp"))
            testSourceFile.set(nativeJ2kTestSource)
            openjpegDir.set(layout.projectDirectory.dir("src/main/cpp/third_party/openjpeg"))
            openjpegObjectFile.set(compileNativeOpenJpegHost.flatMap { it.objectFile })
            corpusDir.set(nativeJ2kCorpusDir)
            cxxCompilerExecutable.set(hostCxxCompilerProvider)
            cxxCompilerVersion.set(hostCxxCompilerVersionProvider)
            hostOsName.set(hostOsNameProvider)
            hostOsArch.set(hostOsArchProvider)
            outputDir.set(layout.buildDirectory.dir("native-tests/j2k"))
            resultFile.set(layout.buildDirectory.file("native-tests/j2k/test-passed.txt"))
        }
    } else {
        null
    }

val compileNativeVorbisHost =
    if (hasNativeVorbisTestSource) {
        tasks.register<CompileNativeVorbisHostTask>("compileNativeVorbisHost") {
            group = "verification"
            description = "Compiles host libogg/libvorbisenc amalgamated C objects for linkpoint_vorbis tests using CC or cc."
            oggDir.set(layout.projectDirectory.dir("src/main/cpp/third_party/ogg"))
            vorbisDir.set(layout.projectDirectory.dir("src/main/cpp/third_party/vorbis"))
            cCompilerExecutable.set(hostCCompilerProvider)
            cCompilerVersion.set(hostCCompilerVersionProvider)
            hostOsName.set(hostOsNameProvider)
            hostOsArch.set(hostOsArchProvider)
            oggObjectFile.set(layout.buildDirectory.file("native-tests/vorbis-obj/ogg_amalgam.o"))
            vorbisObjectFile.set(layout.buildDirectory.file("native-tests/vorbis-obj/vorbis_amalgam.o"))
        }
    } else {
        null
    }

val testNativeVorbis =
    if (hasNativeVorbisTestSource && compileNativeVorbisHost != null) {
        tasks.register<TestNativeVorbisTask>("testNativeVorbis") {
            group = "verification"
            description = "Compiles and runs host C++17 libogg/libvorbisenc tests for linkpoint_vorbis using CC/cc and CXX/c++."
            headerFile.set(layout.projectDirectory.file("src/main/cpp/linkpoint_vorbis.h"))
            sourceFile.set(layout.projectDirectory.file("src/main/cpp/linkpoint_vorbis.cpp"))
            testSourceFile.set(nativeVorbisTestSource)
            oggDir.set(layout.projectDirectory.dir("src/main/cpp/third_party/ogg"))
            vorbisDir.set(layout.projectDirectory.dir("src/main/cpp/third_party/vorbis"))
            oggObjectFile.set(compileNativeVorbisHost.flatMap { it.oggObjectFile })
            vorbisObjectFile.set(compileNativeVorbisHost.flatMap { it.vorbisObjectFile })
            cxxCompilerExecutable.set(hostCxxCompilerProvider)
            cxxCompilerVersion.set(hostCxxCompilerVersionProvider)
            hostOsName.set(hostOsNameProvider)
            hostOsArch.set(hostOsArchProvider)
            outputDir.set(layout.buildDirectory.dir("native-tests/vorbis"))
            resultFile.set(layout.buildDirectory.file("native-tests/vorbis/test-passed.txt"))
        }
    } else {
        null
    }

tasks.named("check") {
    verifyDesignTokensParity?.let { dependsOn(it) }
    testNativeTexcomp?.let { dependsOn(it) }
    testNativeJ2k?.let { dependsOn(it) }
    testNativeVorbis?.let { dependsOn(it) }
}

if (hasAppBenchmarkTestSources) {
    val rootProjectDir = rootProject.layout.projectDirectory
    val appBenchmarkReportDir =
        providers
            .gradleProperty("linkpoint.benchmark.reportDir")
            .map { rootProjectDir.dir(it) }
            .orElse(layout.buildDirectory.dir("reports/benchmarks"))
    tasks.register<Test>("benchmarkTest") {
        group = "verification"
        description = "Runs opt-in wall-clock microbenchmark tests for :app in isolation."
        useJUnit()
        include("**/*BenchmarkTest.class")
        maxHeapSize = "2g"
        maxParallelForks = 1
        timeout.set(Duration.ofMinutes(10))
        outputs.upToDateWhen { false }
        jvmArgumentProviders.add(BenchmarkReportDirArgProvider(appBenchmarkReportDir))
        doFirst {
            val reportDirFile = appBenchmarkReportDir.get().asFile
            if (reportDirFile.isDirectory) {
                reportDirFile.listFiles { file -> file.isFile && file.name.endsWith(".json") }?.forEach { it.delete() }
            } else {
                reportDirFile.mkdirs()
            }
        }
        val debugUnitTests = tasks.withType<Test>().matching { it.name == "testDebugUnitTest" }
        testClassesDirs = files(providers.provider { debugUnitTests.map { it.testClassesDirs } })
        classpath = files(providers.provider { debugUnitTests.map { it.classpath } })
        prepareRobolectricDependencies?.let { robolectricTask ->
            dependsOn(robolectricTask)
            jvmArgumentProviders.add(
                RobolectricOfflineArgProvider(
                    robolectricTask.map { it.destinationDir },
                ),
            )
        }
        testLogging {
            events(TestLogEvent.FAILED, TestLogEvent.SKIPPED)
            exceptionFormat = TestExceptionFormat.FULL
            showExceptions = true
            showCauses = true
            showStackTraces = true
        }
    }
}
