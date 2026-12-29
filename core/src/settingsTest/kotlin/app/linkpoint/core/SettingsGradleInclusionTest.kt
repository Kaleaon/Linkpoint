package app.linkpoint.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Behavioral regression tests for conditional `:mockgrid` inclusion in root `settings.gradle.kts`.
 *
 * Runs the repository's Gradle wrapper against isolated temporary project directories containing
 * a copy of root `settings.gradle.kts` to verify:
 *  - slim checkouts without `mockgrid/` configure cleanly with `:core` only,
 *  - a regular file named `mockgrid` does not trigger `:mockgrid` inclusion or a Gradle failure,
 *  - full checkouts containing `mockgrid/` include both `:core` and `:mockgrid`, and
 *  - Gradle configuration cache invalidates when `mockgrid/` is added or removed between runs.
 */
class SettingsGradleInclusionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun slimLayoutWithoutMockgridConfiguresCoreOnly() {
        val projectDir = createProjectLayout(includeMockgridDir = false)

        val result = runGradleProjects(projectDir)

        assertEquals("Expected Gradle projects to succeed on slim layout:\n${result.output}", 0, result.exitCode)
        assertTrue("Expected :core to be included:\n${result.output}", result.output.contains("Project ':core'"))
        assertFalse("Expected :mockgrid to be excluded:\n${result.output}", result.output.contains("Project ':mockgrid'"))
    }

    @Test
    fun regularFileNamedMockgridDoesNotFailConfiguration() {
        val projectDir = createProjectLayout(includeMockgridDir = false)
        projectDir.resolve("mockgrid").writeText("not a directory\n")

        val result = runGradleProjects(projectDir)

        assertEquals("Expected Gradle projects to succeed when mockgrid is a regular file:\n${result.output}", 0, result.exitCode)
        assertTrue("Expected :core to be included:\n${result.output}", result.output.contains("Project ':core'"))
        assertFalse("Expected :mockgrid to be excluded:\n${result.output}", result.output.contains("Project ':mockgrid'"))
    }

    @Test
    fun fullLayoutWithMockgridIncludesCoreAndMockgrid() {
        val projectDir = createProjectLayout(includeMockgridDir = true)

        val result = runGradleProjects(projectDir)

        assertEquals("Expected Gradle projects to succeed on full layout:\n${result.output}", 0, result.exitCode)
        assertTrue("Expected :core to be included:\n${result.output}", result.output.contains("Project ':core'"))
        assertTrue("Expected :mockgrid to be included:\n${result.output}", result.output.contains("Project ':mockgrid'"))
    }

    @Test
    fun configurationCacheInvalidatesWhenMockgridDirectoryChanges() {
        val projectDir = createProjectLayout(includeMockgridDir = false)

        val slimFirst = runGradleProjects(projectDir, enableConfigurationCache = true)
        assertEquals("Expected initial slim run to succeed:\n${slimFirst.output}", 0, slimFirst.exitCode)
        assertFalse("Expected :mockgrid excluded on initial slim run:\n${slimFirst.output}", slimFirst.output.contains("Project ':mockgrid'"))

        val mockgridDir = projectDir.resolve("mockgrid")
        assertTrue("Failed to create mockgrid directory", mockgridDir.mkdirs())
        mockgridDir.resolve("build.gradle.kts").writeText("// stub\n")

        val fullAfterAdd = runGradleProjects(projectDir, enableConfigurationCache = true)
        assertEquals("Expected run after adding mockgrid/ to succeed:\n${fullAfterAdd.output}", 0, fullAfterAdd.exitCode)
        assertTrue("Expected :mockgrid included after adding mockgrid/:\n${fullAfterAdd.output}", fullAfterAdd.output.contains("Project ':mockgrid'"))

        assertTrue("Failed to remove mockgrid directory", mockgridDir.deleteRecursively())

        val slimAfterRemove = runGradleProjects(projectDir, enableConfigurationCache = true)
        assertEquals("Expected run after removing mockgrid/ to succeed:\n${slimAfterRemove.output}", 0, slimAfterRemove.exitCode)
        assertFalse("Expected :mockgrid excluded after removing mockgrid/:\n${slimAfterRemove.output}", slimAfterRemove.output.contains("Project ':mockgrid'"))
    }

    private data class GradleResult(
        val exitCode: Int,
        val output: String,
    )

    private fun createProjectLayout(includeMockgridDir: Boolean): File {
        val repoRoot = resolveRepoRoot()
        val projectDir = tempFolder.newFolder()
        val _ = repoRoot.resolve("settings.gradle.kts").copyTo(projectDir.resolve("settings.gradle.kts"))

        val coreDir = projectDir.resolve("core")
        assertTrue("Failed to create core directory", coreDir.mkdirs())
        coreDir.resolve("build.gradle.kts").writeText("// stub\n")

        if (includeMockgridDir) {
            val mockgridDir = projectDir.resolve("mockgrid")
            assertTrue("Failed to create mockgrid directory", mockgridDir.mkdirs())
            mockgridDir.resolve("build.gradle.kts").writeText("// stub\n")
        }
        return projectDir
    }

    private fun runGradleProjects(
        projectDir: File,
        enableConfigurationCache: Boolean = false,
    ): GradleResult {
        val repoRoot = resolveRepoRoot()
        val isWindows = System.getProperty("os.name").lowercase(Locale.ROOT).contains("win")
        val wrapper = repoRoot.resolve(if (isWindows) "gradlew.bat" else "gradlew")
        assertTrue("Gradle wrapper not found at ${wrapper.absolutePath}", wrapper.isFile)

        val command =
            mutableListOf(
                wrapper.absolutePath,
                "-p",
                projectDir.absolutePath,
                "projects",
                "-Plinkpoint.jvmOnly=true",
                "--no-daemon",
                "--offline",
                "--no-build-cache",
                "-Dorg.gradle.jvmargs=-Xmx512m",
            )
        command.add(if (enableConfigurationCache) "--configuration-cache" else "--no-configuration-cache")

        val outputFile = File.createTempFile("gradle-projects-", ".log", tempFolder.root)
        val process =
            ProcessBuilder(command)
                .directory(projectDir)
                .redirectErrorStream(true)
                .redirectOutput(outputFile)
                .start()

        val finished = process.waitFor(120, TimeUnit.SECONDS)
        if (!finished) {
            val _ = process.destroyForcibly()
            val partial = if (outputFile.isFile) outputFile.readText(Charsets.UTF_8) else ""
            throw AssertionError("Gradle projects timed out after 120s.\nOutput:\n$partial")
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
