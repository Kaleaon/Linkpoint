import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.api.tasks.testing.logging.TestLogEvent
import org.gradle.language.base.plugins.LifecycleBasePlugin
import java.time.Duration

plugins {
    `java-test-fixtures`
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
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
    sourceSets.create("liveTest") {
        compileClasspath += sourceSets.main.get().output
        runtimeClasspath += sourceSets.main.get().output
    }

configurations.named(liveTest.implementationConfigurationName) {
    extendsFrom(configurations.implementation.get())
}

configurations.named(liveTest.runtimeOnlyConfigurationName) {
    extendsFrom(configurations.runtimeOnly.get())
}

kotlin.target.compilations.getByName("liveTest").associateWith(
    kotlin.target.compilations.getByName("main"),
)

tasks.withType<JavaCompile> { options.release.set(17) }

dependencies {
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    "liveTestImplementation"(testFixtures(project(":core")))
    "liveTestImplementation"(libs.junit)
    "liveTestImplementation"(libs.kotlinx.coroutines.test)
}

val coreTestMaxParallelForks =
    providers
        .gradleProperty("linkpoint.coreTestMaxParallelForks")
        .map(String::toInt)
        .orNull
        ?.coerceAtLeast(1)
        ?: (Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1)

tasks.test {
    useJUnit()
    maxHeapSize = "1536m"
    maxParallelForks = coreTestMaxParallelForks
    timeout.set(Duration.ofMinutes(5))
    testLogging {
        events(TestLogEvent.FAILED, TestLogEvent.SKIPPED)
        exceptionFormat = TestExceptionFormat.FULL
        showExceptions = true
        showCauses = true
        showStackTraces = true
    }
}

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
    testLogging {
        events(TestLogEvent.FAILED, TestLogEvent.SKIPPED)
        exceptionFormat = TestExceptionFormat.FULL
        showExceptions = true
        showCauses = true
        showStackTraces = true
    }
}
