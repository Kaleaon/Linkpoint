import com.sun.management.OperatingSystemMXBean
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.api.tasks.testing.logging.TestLogEvent
import java.lang.management.ManagementFactory
import java.time.Duration

plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

tasks.withType<JavaCompile> { options.release.set(17) }

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
        freeCompilerArgs.add("-Xreturn-value-checker=check")
    }
}

val hasCoreTestFixtures = rootProject.layout.projectDirectory.dir("core/src/testFixtures").asFile.isDirectory

dependencies {
    if (hasCoreTestFixtures) {
        implementation(testFixtures(project(":core")))
    }
    implementation(project(":core"))
    testImplementation(libs.junit)
}

application { mainClass.set("MockGridMainKt") }

tasks.register<JavaExec>("runOar") {
    group = "application"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("OarBuilderMainKt")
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

val mockgridTestDefaultMaxForksCap = 2
val configuredMockgridTestMaxParallelForks =
    resolveConfiguredMaxTestForks("linkpoint.mockgridTestMaxParallelForks")
val mockgridTestMaxHeapSize =
    providers
        .gradleProperty("linkpoint.mockgridTestMaxHeapSize")
        .orNull
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: "768m"

tasks.withType<Test>().configureEach {
    jvmArgs(
        "-XX:MaxMetaspaceSize=512m",
        "-XX:+UseG1GC",
        "-XX:SoftRefLRUPolicyMSPerMB=50",
    )
}

tasks.test {
    useJUnit()
    maxHeapSize = mockgridTestMaxHeapSize
    val defaultCap = mockgridTestDefaultMaxForksCap
    if (configuredMockgridTestMaxParallelForks != null) {
        maxParallelForks = configuredMockgridTestMaxParallelForks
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
    timeout.set(Duration.ofMinutes(5))
    testLogging {
        events(TestLogEvent.FAILED, TestLogEvent.SKIPPED)
        exceptionFormat = TestExceptionFormat.FULL
        showExceptions = true
        showCauses = true
        showStackTraces = true
    }
}
