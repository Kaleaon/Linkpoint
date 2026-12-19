package app.linkpoint.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

/**
 * Guardrail enforcing the Android 10 (`minSdk = 29`) baseline across build configuration,
 * production Kotlin sources, and release APK signature verification.
 */
class Android10BaselineGuardrailTest {
    private fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").isFile &&
                File(dir, "app/build.gradle.kts").isFile
            ) {
                return dir
            }
            dir = dir.parentFile
        }
        error("Repository root (settings.gradle.kts + app/build.gradle.kts) not found above user.dir")
    }

    private fun readUtf8(file: File): String = Files.readString(file.toPath(), StandardCharsets.UTF_8)

    private fun parseAppMinSdk(root: File): Int {
        val gradleBuild = readUtf8(File(root, "app/build.gradle.kts"))
        val match = Regex("""\bminSdk\s*=\s*(\d+)\b""").find(gradleBuild)
        assertNotNull("Expected minSdk = <N> in app/build.gradle.kts", match)
        return match!!.groupValues[1].toInt()
    }

    @Test
    fun appMinSdkIsAtLeastAndroid10AndMatchesPublishApksigner() {
        val root = repoRoot()
        val minSdk = parseAppMinSdk(root)
        assertTrue("Expected app minSdk >= 29 (Android 10), got $minSdk", minSdk >= 29)

        val publishWorkflow = readUtf8(File(root, ".github/workflows/publish.yml"))
        val apksignerMatch =
            Regex("""verify\b[^\n]*--min-sdk-version\s+(\d+)\b""").find(publishWorkflow)
        assertNotNull(
            "Expected apksigner verify --min-sdk-version <N> in .github/workflows/publish.yml",
            apksignerMatch,
        )
        val publishMinSdk = apksignerMatch!!.groupValues[1].toInt()
        assertEquals(
            ".github/workflows/publish.yml apksigner --min-sdk-version must match app/build.gradle.kts minSdk",
            minSdk,
            publishMinSdk,
        )
    }

    @Test
    fun productionSourcesDoNotReferencePreAndroid10OrApi29VersionCodes() {
        val root = repoRoot()
        val minSdk = parseAppMinSdk(root)
        assertTrue("Guardrail assumes minSdk >= 29, got $minSdk", minSdk >= 29)

        val mainKotlinDir = File(root, "app/src/main/kotlin")
        assertTrue("Missing production Kotlin source directory: $mainKotlinDir", mainKotlinDir.isDirectory)

        val forbiddenPattern = Regex("""\bBuild\.VERSION_CODES\.(?:O(?:_MR1)?|P|Q)\b""")
        val violations = mutableListOf<String>()

        mainKotlinDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.relativeTo(root).invariantSeparatorsPath }
            .forEach { file ->
                val relPath = file.relativeTo(root).invariantSeparatorsPath
                val content = readUtf8(file)
                content.lineSequence().forEachIndexed { idx, line ->
                    val match = forbiddenPattern.find(line)
                    if (match != null) {
                        violations += "$relPath:${idx + 1}: ${match.value}"
                    }
                }
            }

        assertEquals(
            "Production Kotlin code must not reference Build.VERSION_CODES.O, P, or Q under minSdk = $minSdk",
            emptyList<String>(),
            violations,
        )
    }
}
