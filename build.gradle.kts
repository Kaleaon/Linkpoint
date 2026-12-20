import org.gradle.api.artifacts.VersionCatalogsExtension

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.spotless) apply false
}

val hasLocalTestSuites =
    layout.projectDirectory.dir("app/src/test").asFile.isDirectory ||
        layout.projectDirectory.dir("core/src/test").asFile.isDirectory ||
        layout.projectDirectory.dir("mockgrid").asFile.isDirectory
val isImportBuild =
    providers.gradleProperty("linkpoint.importBuild").orNull?.toBoolean() == true ||
        !hasLocalTestSuites

if (!isImportBuild) {
    apply(plugin = libs.plugins.spotless.get().pluginId)

    val ktlintVersion =
        the<VersionCatalogsExtension>()
            .named("libs")
            .findVersion("ktlint")
            .get()
            .requiredVersion

    val spotlessTaskRequested =
        gradle.startParameter.taskNames.any { taskName ->
            taskName.contains("spotless", ignoreCase = true) ||
                taskName == "check" ||
                taskName.endsWith(":check")
        }

    extensions.configure<com.diffplug.gradle.spotless.SpotlessExtension> {
        if (spotlessTaskRequested &&
            layout.projectDirectory
                .file(".git")
                .asFile
                .exists()
        ) {
            val spotlessRatchetFrom =
                providers
                    .gradleProperty("spotlessRatchetFrom")
                    .map(String::trim)
                    .filter(String::isNotEmpty)
                    .orElse("origin/main")
                    .get()
            if (!spotlessRatchetFrom.equals("none", ignoreCase = true)) {
                ratchetFrom(spotlessRatchetFrom)
            }
        }
        kotlin {
            target("**/*.kt")
            targetExclude("**/build/**", "**/GeneratedCanonical*.kt")
            ktlint(ktlintVersion)
        }
        kotlinGradle {
            target("**/*.kts")
            targetExclude("**/build/**")
            ktlint(ktlintVersion)
        }
    }
}

abstract class InstallGitHooksTask
@javax.inject.Inject
constructor(
    private val execOperations: org.gradle.process.ExecOperations,
) : org.gradle.api.DefaultTask() {
    @get:org.gradle.api.tasks.Internal
    abstract val repoDir: org.gradle.api.file.DirectoryProperty

    @get:org.gradle.api.tasks.InputFiles
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val hookFiles: org.gradle.api.file.ConfigurableFileCollection

    @get:org.gradle.api.tasks.Input
    abstract val expectedHooksPath: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.Input
    abstract val expectedMergeDriverName: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.Input
    abstract val expectedMergeDriverCommand: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.Input
    abstract val expectedVerificationMergeDriverName: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.Input
    abstract val expectedVerificationMergeDriverCommand: org.gradle.api.provider.Property<String>

    @get:org.gradle.api.tasks.OutputFile
    abstract val markerFile: org.gradle.api.file.RegularFileProperty

    private fun resolveGitConfigFiles(rootDir: File): List<File> {
        val gitEntry = File(rootDir, ".git")
        val gitDir =
            when {
                gitEntry.isDirectory -> gitEntry

                gitEntry.isFile -> {
                    val gitDirLine =
                        gitEntry
                            .readLines(Charsets.UTF_8)
                            .firstOrNull { it.trim().startsWith("gitdir:", ignoreCase = true) }
                            ?.substringAfter(":")
                            ?.trim()
                            ?: return emptyList()
                    val candidate = File(gitDirLine)
                    if (candidate.isAbsolute) candidate else File(rootDir, gitDirLine).canonicalFile
                }

                else -> return emptyList()
            }
        val configs = mutableListOf<File>()
        val localConfig = File(gitDir, "config")
        if (localConfig.isFile) configs += localConfig
        val commonDirFile = File(gitDir, "commondir")
        if (commonDirFile.isFile) {
            val commonDirPath = commonDirFile.readText(Charsets.UTF_8).trim()
            if (commonDirPath.isNotEmpty()) {
                val commonDir =
                    if (File(commonDirPath).isAbsolute) {
                        File(commonDirPath)
                    } else {
                        File(gitDir, commonDirPath).canonicalFile
                    }
                val commonConfig = File(commonDir, "config")
                if (commonConfig.isFile && commonConfig != localConfig) {
                    configs += commonConfig
                }
            }
        }
        return configs
    }

    private fun readGitConfigValues(configFiles: List<File>): Map<Pair<String, String>, String> {
        val values = mutableMapOf<Pair<String, String>, String>()
        val sectionRegex = Regex("""^\[([^\]]+)]$""")
        for (configFile in configFiles) {
            var currentSection = ""
            for (rawLine in configFile.readLines(Charsets.UTF_8)) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
                val sectionMatch = sectionRegex.matchEntire(line)
                if (sectionMatch != null) {
                    currentSection = sectionMatch.groupValues[1].trim()
                    continue
                }
                val eqIndex = line.indexOf('=')
                if (eqIndex > 0 && currentSection.isNotEmpty()) {
                    val key = line.substring(0, eqIndex).trim().lowercase()
                    val value = line.substring(eqIndex + 1).trim().removeSurrounding("\"")
                    values[currentSection to key] = value
                }
            }
        }
        return values
    }

    fun checkGitHooksConfigured(): Boolean {
        val rootDir = repoDir.get().asFile
        val configFiles = resolveGitConfigFiles(rootDir)
        if (configFiles.isEmpty()) return false
        val configValues = readGitConfigValues(configFiles)
        if (configValues["core" to "hookspath"] != expectedHooksPath.get()) return false
        if (configValues["merge \"android-strings\"" to "name"] != expectedMergeDriverName.get()) return false
        if (configValues["merge \"android-strings\"" to "driver"] != expectedMergeDriverCommand.get()) return false
        if (configValues["merge \"gradle-verification-metadata\"" to "name"] != expectedVerificationMergeDriverName.get()) return false
        if (configValues["merge \"gradle-verification-metadata\"" to "driver"] != expectedVerificationMergeDriverCommand.get()) return false

        val isWindows = System.getProperty("os.name").lowercase().contains("win")
        if (!isWindows) {
            val gradlewFile = File(rootDir, "gradlew")
            if (gradlewFile.isFile && !gradlewFile.canExecute()) return false
            val gitHooksDir = File(rootDir, ".githooks")
            val hookScripts = gitHooksDir.listFiles()?.filter { it.isFile }.orEmpty()
            if (hookScripts.any { !it.canExecute() }) return false
            val mergeDriverScript = File(rootDir, "tools/ci/merge_strings_xml.py")
            if (mergeDriverScript.isFile && !mergeDriverScript.canExecute()) return false
            val verificationMergeDriverScript = File(rootDir, "tools/ci/merge_verification_metadata_xml.py")
            if (verificationMergeDriverScript.isFile && !verificationMergeDriverScript.canExecute()) return false
        }
        return true
    }

    @org.gradle.api.tasks.TaskAction
    fun configureGitHooksAndDrivers() {
        val rootDir = repoDir.get().asFile
        val gradlewFile = File(rootDir, "gradlew")
        val gitHooksDir = File(rootDir, ".githooks")
        val mergeDriverScript = File(rootDir, "tools/ci/merge_strings_xml.py")
        val verificationMergeDriverScript = File(rootDir, "tools/ci/merge_verification_metadata_xml.py")

        if (gradlewFile.exists()) gradlewFile.setExecutable(true)
        gitHooksDir.listFiles()?.filter { it.isFile }?.forEach { it.setExecutable(true) }
        if (mergeDriverScript.exists()) mergeDriverScript.setExecutable(true)
        if (verificationMergeDriverScript.exists()) verificationMergeDriverScript.setExecutable(true)

        val hooksPath = expectedHooksPath.get()
        val mergeDriverName = expectedMergeDriverName.get()
        val mergeDriverCommand = expectedMergeDriverCommand.get()
        val verificationMergeDriverName = expectedVerificationMergeDriverName.get()
        val verificationMergeDriverCommand = expectedVerificationMergeDriverCommand.get()

        listOf(
            listOf("git", "config", "core.hooksPath", hooksPath),
            listOf(
                "git",
                "config",
                "merge.android-strings.name",
                mergeDriverName,
            ),
            listOf(
                "git",
                "config",
                "merge.android-strings.driver",
                mergeDriverCommand,
            ),
            listOf(
                "git",
                "config",
                "merge.gradle-verification-metadata.name",
                verificationMergeDriverName,
            ),
            listOf(
                "git",
                "config",
                "merge.gradle-verification-metadata.driver",
                verificationMergeDriverCommand,
            ),
        ).forEach { cmd ->
            execOperations.exec {
                workingDir = rootDir
                commandLine(cmd)
            }
        }

        val marker = markerFile.get().asFile
        marker.parentFile?.mkdirs()
        marker.writeText(
            "core.hooksPath=$hooksPath\n" +
                "merge.android-strings.name=$mergeDriverName\n" +
                "merge.android-strings.driver=$mergeDriverCommand\n" +
                "merge.gradle-verification-metadata.name=$verificationMergeDriverName\n" +
                "merge.gradle-verification-metadata.driver=$verificationMergeDriverCommand\n",
            Charsets.UTF_8,
        )
    }
}

if (!isImportBuild && layout.projectDirectory.dir(".githooks").asFile.isDirectory) {
    val installGitHooks =
        tasks.register<InstallGitHooksTask>("installGitHooks") {
            group = "build setup"
            description =
                "Configures git core.hooksPath and the android-strings and gradle-verification-metadata XML merge drivers, " +
                "and ensures gradlew, hook scripts, and the merge drivers are executable."
            repoDir.set(layout.projectDirectory)
            hookFiles.from(
                layout.projectDirectory.dir(".githooks").asFileTree,
                layout.projectDirectory.file("gradlew"),
                layout.projectDirectory.file("tools/ci/merge_strings_xml.py"),
                layout.projectDirectory.file("tools/ci/merge_verification_metadata_xml.py"),
            )
            expectedHooksPath.set(".githooks")
            expectedMergeDriverName.set("Android string XML key-level merge driver")
            expectedMergeDriverCommand.set("python3 tools/ci/merge_strings_xml.py %O %A %B %L")
            expectedVerificationMergeDriverName.set(
                "Gradle verification metadata XML component-level merge driver",
            )
            expectedVerificationMergeDriverCommand.set(
                "python3 tools/ci/merge_verification_metadata_xml.py %O %A %B %L",
            )
            markerFile.set(layout.buildDirectory.file("git-hooks-installed.marker"))
            val gitMarker = layout.projectDirectory.file(".git").asFile
            val ciEnv = providers.environmentVariable("CI")
            val gitHooksDir = layout.projectDirectory.dir(".githooks").asFile
            onlyIf { gitMarker.exists() && gitHooksDir.isDirectory && !ciEnv.isPresent }
            outputs.upToDateWhen { task ->
                (task as InstallGitHooksTask).checkGitHooksConfigured()
            }
        }

    listOf(
        ":app" to "preBuild",
        ":core" to "compileKotlin",
        ":mockgrid" to "compileKotlin",
        ":wear" to "preBuild",
    ).forEach { (projectPath, taskName) ->
        findProject(projectPath)?.let { targetProject ->
            targetProject.tasks.matching { it.name == taskName }.configureEach {
                dependsOn(installGitHooks)
            }
        }
    }
}
