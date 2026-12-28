import com.sun.management.OperatingSystemMXBean
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.api.tasks.testing.logging.TestLogEvent
import org.gradle.process.CommandLineArgumentProvider
import java.io.File
import java.lang.management.ManagementFactory
import java.time.Duration

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

apply(from = rootProject.file("gradle/signing.gradle.kts"))

val hasWearUnitTestSources = layout.projectDirectory.dir("src/test").asFile.isDirectory

val wearRobolectricSdk =
    if (hasWearUnitTestSources) {
        configurations.create("wearRobolectricSdk") {
            isCanBeConsumed = false
            isCanBeResolved = true
        }
    } else {
        null
    }

val prepareWearRobolectricDependencies =
    wearRobolectricSdk?.let { sdkConfig ->
        tasks.register<Sync>("prepareWearRobolectricDependencies") {
            from(sdkConfig)
            into(layout.buildDirectory.dir("robolectric-deps"))
        }
    }

class WearRobolectricOfflineArgProvider(
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    val dependencyDir: Provider<File>,
) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> = listOf(
        "-Drobolectric.offline=true",
        "-Drobolectric.dependency.dir=${dependencyDir.get().absolutePath}",
    )
}

android {
    namespace = "app.linkpoint.wear"
    compileSdk = 37

    defaultConfig {
        // Must match :app's applicationId so the Wearable Data Layer pairs phone & watch.
        applicationId = "app.linkpoint.viewer"
        minSdk = 30
        targetSdk = 37
        versionCode = 1
        versionName = "2.0.0"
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

    buildTypes {
        debug {
            isPseudoLocalesEnabled = true
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            // Respect repository no-R8 build policy (Dec 15, 2026 directive).
            isMinifyEnabled = false
            isShrinkResources = false
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    androidResources {
        generateLocaleConfig = true
    }

    bundle {
        language {
            // Keep all Tier-1 language resources packaged so phone-synced per-app locales work
            // offline without Play Core dynamic language splits.
            enableSplit = false
        }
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
                    "DebugProbesKt.bin",
                )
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

    // Keep Robolectric unit test workers inside an 8 GB container memory budget
    // alongside the Gradle and Kotlin daemons. Default to 1 worker fork on
    // memory-constrained hosts (<= 10 GiB, evaluated at execution time so host
    // CPU/RAM values are not baked into the configuration cache), cap larger
    // hosts at defaultCap (2), and allow explicit override via
    // -Plinkpoint.wearTestMaxParallelForks=<N> or -Plinkpoint.maxTestForks=<N>.
    val wearTestDefaultMaxForksCap = 2
    val configuredWearTestMaxParallelForks = resolveConfiguredMaxTestForks("linkpoint.wearTestMaxParallelForks")
    val wearTestMaxHeapSize =
        providers
            .gradleProperty("linkpoint.wearTestMaxHeapSize")
            .orNull
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: "1536m"

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
        unitTests.all { test ->
            test.enabled = hasWearUnitTestSources
            test.maxHeapSize = wearTestMaxHeapSize
            test.timeout.set(Duration.ofMinutes(5))
            val defaultCap = wearTestDefaultMaxForksCap
            if (configuredWearTestMaxParallelForks != null) {
                test.maxParallelForks = configuredWearTestMaxParallelForks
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
                "-XX:MaxMetaspaceSize=512m",
                "-XX:+UseG1GC",
                "-XX:SoftRefLRUPolicyMSPerMB=50",
            )
            prepareWearRobolectricDependencies?.let { robolectricTask ->
                test.dependsOn(robolectricTask)
                test.jvmArgumentProviders.add(
                    WearRobolectricOfflineArgProvider(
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
    }

    lint {
        abortOnError = true
        warningsAsErrors = true
        checkReleaseBuilds = true
        informational += "LintBaseline"
        informational += "ObsoleteLintCustomCheck"
        error += "LintBaselineFixed"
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
    // Lightweight shared presence contract and PresenceStatus only (no Filament, WebRTC, or native libs).
    implementation(project(":core"))

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.play.services.wearable)
    implementation(libs.wear.compose.foundation)
    implementation(libs.wear.compose.material)
    implementation(libs.wear.tiles)
    implementation(libs.wear.protolayout)
    implementation(libs.wear.protolayout.material)
    implementation(libs.wear.protolayout.expression)
    implementation(libs.wear.complications.data.source.ktx)

    if (hasWearUnitTestSources) {
        testImplementation(libs.junit)
        testImplementation(libs.kotlinx.coroutines.test)
        testImplementation(platform(libs.compose.bom))
        testImplementation(libs.robolectric)
        testImplementation(libs.androidx.test.core.ktx)
        testImplementation(libs.androidx.test.ext.junit)
        testImplementation(libs.compose.ui.test.junit4)
        "wearRobolectricSdk"(libs.robolectric.android.all)
        debugImplementation(platform(libs.compose.bom))
        debugImplementation(libs.compose.ui.test.manifest)
    }
}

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
