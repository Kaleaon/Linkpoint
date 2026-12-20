package app.linkpoint.viewer

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Verifies release APK packaging invariants in `app/build.gradle.kts`:
 * - `packaging.dex.useLegacyPackaging = true` compresses unminified `classes*.dex` inside the APK
 *   so universal dual-ARM builds stay under the 210 MiB release ceiling while `isMinifyEnabled = false`.
 * - `packaging.jniLibs.useLegacyPackaging = false` keeps native `.so` libraries uncompressed so
 *   16 KB ELF page alignment (`zipalign -c -P 16 4`) is preserved.
 */
class AppPackagingConfigTest {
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
        error("repo root (settings.gradle.kts + app/build.gradle.kts) not found above user.dir")
    }

    private fun stripComments(script: String): String = script
        .replace(Regex("""/\*.*?\*/""", setOf(RegexOption.DOT_MATCHES_ALL)), "")
        .replace(Regex("""(?m)//.*$"""), "")

    @Test
    fun releaseVariantExcludesX86NativeLibsFromDependencyAars() {
        // Raw text, not stripComments: the "/*.so" exclude patterns
        // themselves look like block-comment delimiters to that stripper.
        val appBuild = Files.readString(File(repoRoot(), "app/build.gradle.kts").toPath())
        // abiFilters alone can retain prebuilt x86/x86_64 .so files from
        // dependency AARs; the release variant must also exclude them at
        // packaging time (debug/benchmark x86_64 builds are unaffected).
        assertTrue(
            "release variant must exclude x86 native libs at packaging time",
            appBuild.contains("variant.packaging.jniLibs.excludes.addAll(") &&
                appBuild.contains("\"**/x86/*.so\"") &&
                appBuild.contains("\"**/x86_64/*.so\""),
        )
        assertTrue(
            "release abiFilters must stay ARM-only",
            Regex("""abiFilters \+= listOf\("arm64-v8a", "armeabi-v7a"\)""").find(appBuild) != null,
        )
    }

    @Test
    fun packagingCompressesDexWhileKeepingJniLibsUncompressedFor16KbAlignment() {
        val appBuild = stripComments(Files.readString(File(repoRoot(), "app/build.gradle.kts").toPath()))
        assertTrue(
            "app/build.gradle.kts must set packaging.dex.useLegacyPackaging = true to keep the unminified release APK under budget",
            Regex("""dex\s*\{\s*useLegacyPackaging\s*=\s*true\s*\}""").find(appBuild) != null,
        )
        assertTrue(
            "app/build.gradle.kts must set packaging.jniLibs.useLegacyPackaging = false for 16 KB ELF page alignment",
            Regex("""jniLibs\s*\{\s*useLegacyPackaging\s*=\s*false\s*\}""").find(appBuild) != null,
        )
    }
}
