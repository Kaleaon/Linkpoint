package app.linkpoint.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Behavioral regression test ensuring `:core:benchmarkTest` does not invalidate Gradle's
 * configuration cache when `GITHUB_SHA`, `GITHUB_REF_NAME`, or `GITHUB_REF` change between runs.
 */
class BenchmarkConfigurationCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun coreBenchmarkTestReusesConfigurationCacheWhenGitHubEnvChanges() {
        val projectCacheDir = tempFolder.newFolder("project-cache")

        val firstRun =
            runCoreBenchmarkDryRun(
                projectCacheDir = projectCacheDir,
                envOverrides =
                mapOf(
                    "GITHUB_SHA" to "1111111111111111111111111111111111111111",
                    "GITHUB_REF_NAME" to "main",
                    "GITHUB_REF" to "refs/heads/main",
                ),
            )
        assertEquals(
            "Expected initial :core:benchmarkTest --dry-run to succeed:\n${firstRun.output}",
            0,
            firstRun.exitCode,
        )
        assertTrue(
            "Expected initial run to store a configuration cache entry:\n${firstRun.output}",
            firstRun.output.contains("Configuration cache entry stored."),
        )

        val secondRun =
            runCoreBenchmarkDryRun(
                projectCacheDir = projectCacheDir,
                envOverrides =
                mapOf(
                    "GITHUB_SHA" to "2222222222222222222222222222222222222222",
                    "GITHUB_REF_NAME" to "feature/config-cache-reuse",
                    "GITHUB_REF" to "refs/heads/feature/config-cache-reuse",
                ),
            )
        assertEquals(
            "Expected second :core:benchmarkTest --dry-run to succeed:\n${secondRun.output}",
            0,
            secondRun.exitCode,
        )
        assertTrue(
            "Expected second run with different GITHUB_SHA/GITHUB_REF_NAME to reuse configuration cache:\n${secondRun.output}",
            secondRun.output.contains("Reusing configuration cache.") ||
                secondRun.output.contains("Configuration cache entry reused."),
        )
    }

    private data class GradleResult(
        val exitCode: Int,
        val output: String,
    )

    private fun runCoreBenchmarkDryRun(
        projectCacheDir: File,
        envOverrides: Map<String, String>,
    ): GradleResult {
        val repoRoot = resolveRepoRoot()
        val isWindows = System.getProperty("os.name").lowercase(Locale.ROOT).contains("win")
        val wrapper = repoRoot.resolve(if (isWindows) "gradlew.bat" else "gradlew")
        assertTrue("Gradle wrapper not found at ${wrapper.absolutePath}", wrapper.isFile)

        val command =
            listOf(
                wrapper.absolutePath,
                ":core:benchmarkTest",
                "--dry-run",
                "-Plinkpoint.jvmOnly=true",
                "--configuration-cache",
                "--project-cache-dir",
                projectCacheDir.absolutePath,
                "--no-daemon",
                "--offline",
                "--no-build-cache",
                "-Dorg.gradle.jvmargs=-Xmx512m",
            )

        val outputFile = File.createTempFile("gradle-benchmark-cc-", ".log", tempFolder.root)
        val processBuilder =
            ProcessBuilder(command)
                .directory(repoRoot)
                .redirectErrorStream(true)
                .redirectOutput(outputFile)
        val env = processBuilder.environment()
        for ((key, value) in envOverrides) {
            env[key] = value
        }

        val process = processBuilder.start()
        val finished = process.waitFor(180, TimeUnit.SECONDS)
        if (!finished) {
            val _ = process.destroyForcibly()
            val partial = if (outputFile.isFile) outputFile.readText(Charsets.UTF_8) else ""
            throw AssertionError("Gradle :core:benchmarkTest --dry-run timed out after 180s.\nOutput:\n$partial")
        }
        return GradleResult(
            exitCode = process.exitValue(),
            output = outputFile.readText(Charsets.UTF_8),
        )
    }

    private fun resolveRepoRoot(): File {
        var dir: File? = File(".").canonicalFile
        while (dir != null) {
            if (dir.resolve("settings.gradle.kts").isFile && dir.resolve("gradlew").isFile) {
                return dir
            }
            dir = dir.parentFile
        }
        error("Could not locate repository root containing settings.gradle.kts from ${File(".").absolutePath}")
    }
}
