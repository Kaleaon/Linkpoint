import com.sun.management.OperatingSystemMXBean
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.api.tasks.testing.logging.TestLogEvent
import org.gradle.language.base.plugins.LifecycleBasePlugin
import org.gradle.process.CommandLineArgumentProvider
import java.lang.management.ManagementFactory
import java.time.Duration

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

val hasLocalTestSuites =
    rootProject.layout.projectDirectory.dir("app/src/test").asFile.isDirectory ||
        rootProject.layout.projectDirectory.dir("core/src/test").asFile.isDirectory ||
        rootProject.layout.projectDirectory.dir("mockgrid").asFile.isDirectory
val isImportBuild =
    providers.gradleProperty("linkpoint.importBuild").orNull?.toBoolean() == true ||
        !hasLocalTestSuites
val hasTestFixtures =
    !isImportBuild && layout.projectDirectory.dir("src/testFixtures").asFile.isDirectory
val hasUnitTestSources =
    !isImportBuild && layout.projectDirectory.dir("src/test").asFile.isDirectory
val hasLiveTestSources =
    !isImportBuild && layout.projectDirectory.dir("src/liveTest").asFile.isDirectory
val hasBenchmarkTestSources =
    !isImportBuild && layout.projectDirectory.dir("src/benchmarkTest").asFile.isDirectory
val hasSettingsTestSources =
    !isImportBuild && layout.projectDirectory.dir("src/settingsTest").asFile.isDirectory

if (hasTestFixtures) {
    apply(plugin = "java-test-fixtures")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
        freeCompilerArgs.add("-Xreturn-value-checker=check")
    }
}

val liveTest =
    if (hasLiveTestSources) {
        sourceSets.create("liveTest") {
            compileClasspath += sourceSets.main.get().output
            runtimeClasspath += sourceSets.main.get().output
        }
    } else {
        null
    }

val benchmarkTest =
    if (hasBenchmarkTestSources) {
        sourceSets.create("benchmarkTest") {
            compileClasspath += sourceSets.main.get().output
            runtimeClasspath += sourceSets.main.get().output
        }
    } else {
        null
    }

val settingsTest =
    if (hasSettingsTestSources) {
        sourceSets.create("settingsTest") {
            compileClasspath += sourceSets.main.get().output
            runtimeClasspath += sourceSets.main.get().output
        }
    } else {
        null
    }

if (liveTest != null) {
    configurations.named(liveTest.implementationConfigurationName) {
        extendsFrom(configurations.implementation.get())
    }
    configurations.named(liveTest.runtimeOnlyConfigurationName) {
        extendsFrom(configurations.runtimeOnly.get())
    }
    kotlin.target.compilations.getByName("liveTest").associateWith(
        kotlin.target.compilations.getByName("main"),
    )
}

if (benchmarkTest != null) {
    configurations.named(benchmarkTest.implementationConfigurationName) {
        extendsFrom(configurations.implementation.get())
    }
    configurations.named(benchmarkTest.runtimeOnlyConfigurationName) {
        extendsFrom(configurations.runtimeOnly.get())
    }
    kotlin.target.compilations.getByName("benchmarkTest").associateWith(
        kotlin.target.compilations.getByName("main"),
    )
}

if (settingsTest != null) {
    configurations.named(settingsTest.implementationConfigurationName) {
        extendsFrom(configurations.implementation.get())
    }
    configurations.named(settingsTest.runtimeOnlyConfigurationName) {
        extendsFrom(configurations.runtimeOnly.get())
    }
    kotlin.target.compilations.getByName("settingsTest").associateWith(
        kotlin.target.compilations.getByName("main"),
    )
}

tasks.withType<JavaCompile> { options.release.set(17) }

dependencies {
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)
    if (hasUnitTestSources) {
        testImplementation(libs.junit)
        testImplementation(libs.kotlinx.coroutines.test)
    }
    if (liveTest != null) {
        if (hasTestFixtures) {
            "liveTestImplementation"(testFixtures(project(":core")))
        }
        "liveTestImplementation"(libs.junit)
        "liveTestImplementation"(libs.kotlinx.coroutines.test)
    }
    if (benchmarkTest != null) {
        if (hasTestFixtures) {
            "benchmarkTestImplementation"(testFixtures(project(":core")))
        }
        "benchmarkTestImplementation"(libs.junit)
        "benchmarkTestImplementation"(libs.kotlinx.coroutines.test)
    }
    if (settingsTest != null) {
        "settingsTestImplementation"(libs.junit)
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

val coreTestDefaultMaxForksCap = 2
val configuredCoreTestMaxParallelForks = resolveConfiguredMaxTestForks("linkpoint.coreTestMaxParallelForks")
val coreTestMaxHeapSize =
    providers
        .gradleProperty("linkpoint.coreTestMaxHeapSize")
        .orNull
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: "1024m"

tasks.withType<Test>().configureEach {
    jvmArgs(
        "-XX:MaxMetaspaceSize=512m",
        "-XX:+UseG1GC",
        "-XX:SoftRefLRUPolicyMSPerMB=50",
    )
}

tasks.test {
    enabled = hasUnitTestSources
    useJUnit()
    maxHeapSize = coreTestMaxHeapSize
    val defaultCap = coreTestDefaultMaxForksCap
    if (configuredCoreTestMaxParallelForks != null) {
        maxParallelForks = configuredCoreTestMaxParallelForks
    } else {
        doFirst(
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
    timeout.set(Duration.ofMinutes(10))
    testLogging {
        events(TestLogEvent.FAILED, TestLogEvent.SKIPPED)
        exceptionFormat = TestExceptionFormat.FULL
        showExceptions = true
        showCauses = true
        showStackTraces = true
    }
}

if (liveTest != null) {
    tasks.named("testClasses") {
        dependsOn("compileLiveTestKotlin")
    }
    tasks.named("check") {
        dependsOn("compileLiveTestKotlin")
    }
    val liveLatencyReportDir = layout.buildDirectory.dir("reports/live-latency").get().asFile
    tasks.register<Test>("liveTest") {
        description = "Runs live simulator tests against a real OpenSim or Second Life grid."
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        testClassesDirs = liveTest.output.classesDirs
        classpath = liveTest.runtimeClasspath
        useJUnit()
        maxHeapSize = "4g"
        // Serial: OpenSim/SL live tests share one simulator and avatar account,
        // so parallel forks collide with LoginFailure.
        maxParallelForks = 1
        timeout.set(Duration.ofMinutes(20))
        systemProperty("linkpoint.liveLatency.reportDir", liveLatencyReportDir.absolutePath)
        doFirst {
            liveLatencyReportDir.mkdirs()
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

class BenchmarkReportDirArgProvider(
    @get:Internal
    val reportDir: Provider<Directory>,
) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> = listOf(
        "-Dlinkpoint.benchmark.reportDir=${reportDir.get().asFile.absolutePath}",
    )
}

if (benchmarkTest != null) {
    tasks.named("testClasses") {
        dependsOn("compileBenchmarkTestKotlin")
    }
    tasks.named("check") {
        dependsOn("compileBenchmarkTestKotlin")
    }
    val rootProjectDir = rootProject.layout.projectDirectory
    val coreBenchmarkReportDir =
        providers
            .gradleProperty("linkpoint.benchmark.reportDir")
            .map { rootProjectDir.dir(it) }
            .orElse(layout.buildDirectory.dir("reports/benchmarks"))
    tasks.register<Test>("benchmarkTest") {
        description = "Runs opt-in wall-clock microbenchmark tests for :core in isolation."
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        testClassesDirs = benchmarkTest.output.classesDirs
        classpath = benchmarkTest.runtimeClasspath
        useJUnit()
        maxHeapSize = "2g"
        maxParallelForks = 1
        timeout.set(Duration.ofMinutes(10))
        outputs.upToDateWhen { false }
        jvmArgumentProviders.add(BenchmarkReportDirArgProvider(coreBenchmarkReportDir))
        doFirst {
            val reportDirFile = coreBenchmarkReportDir.get().asFile
            if (reportDirFile.isDirectory) {
                reportDirFile.listFiles { file -> file.isFile && file.name.endsWith(".json") }?.forEach { it.delete() }
            } else {
                reportDirFile.mkdirs()
            }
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

if (settingsTest != null) {
    tasks.named("testClasses") {
        dependsOn("compileSettingsTestKotlin")
    }
    tasks.named("check") {
        dependsOn("compileSettingsTestKotlin")
    }
    tasks.register<Test>("settingsTest") {
        description = "Runs Gradle settings.gradle.kts inclusion and configuration-cache tests in isolation."
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        testClassesDirs = settingsTest.output.classesDirs
        classpath = settingsTest.runtimeClasspath
        useJUnit()
        maxHeapSize = coreTestMaxHeapSize
        maxParallelForks = 1
        timeout.set(Duration.ofMinutes(10))
        testLogging {
            events(TestLogEvent.FAILED, TestLogEvent.SKIPPED)
            exceptionFormat = TestExceptionFormat.FULL
            showExceptions = true
            showCauses = true
            showStackTraces = true
        }
    }
}
