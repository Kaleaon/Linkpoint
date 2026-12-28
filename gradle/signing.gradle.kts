import java.io.File

// Shared debug and release signing resolution for Android modules (:app, :wear, :macrobenchmark).
//
// Optional external debug signing via Gradle properties or environment
// variables (DEBUG_KEYSTORE_PATH, DEBUG_KEYSTORE_PASSWORD, DEBUG_KEY_ALIAS,
// DEBUG_KEY_PASSWORD). When all four are omitted, AGP uses the standard
// local ~/.android/debug.keystore. Partial configuration, missing files, or
// paths inside the repository workspace fail fast so debug keystores are
// never accidentally committed or silently ignored.
fun optionalDebugSigningInput(name: String): String? = providers.gradleProperty(name).orNull?.takeIf { it.isNotBlank() }
    ?: providers.environmentVariable(name).orNull?.takeIf { it.isNotBlank() }

val debugKeystorePath = optionalDebugSigningInput("DEBUG_KEYSTORE_PATH")
val debugKeystorePassword = optionalDebugSigningInput("DEBUG_KEYSTORE_PASSWORD")
val debugKeyAlias = optionalDebugSigningInput("DEBUG_KEY_ALIAS")
val debugKeyPassword = optionalDebugSigningInput("DEBUG_KEY_PASSWORD")

val providedDebugSigningVars =
    listOfNotNull(
        debugKeystorePath?.let { "DEBUG_KEYSTORE_PATH" },
        debugKeystorePassword?.let { "DEBUG_KEYSTORE_PASSWORD" },
        debugKeyAlias?.let { "DEBUG_KEY_ALIAS" },
        debugKeyPassword?.let { "DEBUG_KEY_PASSWORD" },
    )
val missingDebugSigningVars =
    buildList {
        if (debugKeystorePath == null) add("DEBUG_KEYSTORE_PATH")
        if (debugKeystorePassword == null) add("DEBUG_KEYSTORE_PASSWORD")
        if (debugKeyAlias == null) add("DEBUG_KEY_ALIAS")
        if (debugKeyPassword == null) add("DEBUG_KEY_PASSWORD")
    }
val hasDebugSigning = missingDebugSigningVars.isEmpty()

val debugKeystoreFile: File? =
    if (providedDebugSigningVars.isEmpty()) {
        null
    } else if (!hasDebugSigning) {
        throw org.gradle.api.GradleException(
            "Partial external debug signing configuration (${providedDebugSigningVars.joinToString(", ")} set), " +
                "but missing: ${missingDebugSigningVars.joinToString(", ")}. " +
                "Provide all four DEBUG_KEYSTORE_* values or unset all of them to use ~/.android/debug.keystore.",
        )
    } else {
        val resolvedFile = rootProject.file(debugKeystorePath!!)
        val repoRootCanonical = rootProject.rootDir.canonicalFile.toPath()
        val keystoreCanonical = resolvedFile.canonicalFile.toPath()
        if (keystoreCanonical.startsWith(repoRootCanonical)) {
            throw org.gradle.api.GradleException(
                "External debug keystore (DEBUG_KEYSTORE_PATH) must reside outside the repository tree " +
                    "to prevent accidental commits: ${resolvedFile.path}",
            )
        }
        if (!resolvedFile.isFile) {
            throw org.gradle.api.GradleException(
                "External debug signing is configured, but DEBUG_KEYSTORE_PATH does not point to an existing file: " +
                    resolvedFile.path,
            )
        }
        resolvedFile
    }

// Release signing is supplied externally via environment variables
// (RELEASE_KEYSTORE_PATH, RELEASE_STORE_PASSWORD, RELEASE_KEY_ALIAS,
// RELEASE_KEY_PASSWORD). Local unconfigured release builds remain unsigned
// (app-release-unsigned.apk / wear-release-unsigned.apk). Pass
// -PrequireReleaseSigning=true in CI publish workflows to fail closed if any
// signing variable is missing.
val releaseKeystorePath =
    providers.environmentVariable("RELEASE_KEYSTORE_PATH").orNull?.takeIf { it.isNotBlank() }
val releaseStorePassword =
    providers.environmentVariable("RELEASE_STORE_PASSWORD").orNull?.takeIf { it.isNotBlank() }
val releaseKeyAlias = providers.environmentVariable("RELEASE_KEY_ALIAS").orNull?.takeIf { it.isNotBlank() }
val releaseKeyPassword = providers.environmentVariable("RELEASE_KEY_PASSWORD").orNull?.takeIf { it.isNotBlank() }
val requireReleaseSigning =
    providers.gradleProperty("requireReleaseSigning").orNull.equals("true", ignoreCase = true)

val missingReleaseSigningVars =
    buildList {
        if (releaseKeystorePath == null) add("RELEASE_KEYSTORE_PATH")
        if (releaseStorePassword == null) add("RELEASE_STORE_PASSWORD")
        if (releaseKeyAlias == null) add("RELEASE_KEY_ALIAS")
        if (releaseKeyPassword == null) add("RELEASE_KEY_PASSWORD")
    }
val hasReleaseSigning = missingReleaseSigningVars.isEmpty()
val releaseKeystoreFile: File? =
    if (hasReleaseSigning) {
        rootProject.file(releaseKeystorePath!!)
    } else {
        null
    }

if (requireReleaseSigning) {
    if (!hasReleaseSigning) {
        throw org.gradle.api.GradleException(
            "Release signing is required (-PrequireReleaseSigning=true), " +
                "but missing environment variable(s): ${missingReleaseSigningVars.joinToString(", ")}",
        )
    }
    if (!releaseKeystoreFile!!.isFile) {
        throw org.gradle.api.GradleException(
            "Release signing is required (-PrequireReleaseSigning=true), " +
                "but RELEASE_KEYSTORE_PATH does not point to an existing file.",
        )
    }
}

extra["linkpointHasDebugSigning"] = hasDebugSigning
extra["linkpointDebugKeystoreFile"] = debugKeystoreFile
extra["linkpointDebugKeystorePassword"] = debugKeystorePassword
extra["linkpointDebugKeyAlias"] = debugKeyAlias
extra["linkpointDebugKeyPassword"] = debugKeyPassword

extra["linkpointHasReleaseSigning"] = hasReleaseSigning
extra["linkpointReleaseKeystoreFile"] = releaseKeystoreFile
extra["linkpointReleaseStorePassword"] = releaseStorePassword
extra["linkpointReleaseKeyAlias"] = releaseKeyAlias
extra["linkpointReleaseKeyPassword"] = releaseKeyPassword
