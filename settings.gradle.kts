pluginManagement {
    repositories {
        maven { url = java.net.URI("https://maven-central.storage-download.googleapis.com/maven2/") }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven { url = java.net.URI("https://maven-central.storage-download.googleapis.com/maven2/") }
        google()
        mavenCentral()
    }
}

rootProject.name = "linkpoint-android"
val hasLocalTestSuites =
    file("app/src/test").isDirectory ||
        file("core/src/test").isDirectory ||
        file("mockgrid").isDirectory
val isImportBuild =
    providers.gradleProperty("linkpoint.importBuild").orNull?.toBoolean() == true ||
        !hasLocalTestSuites
include(":core")
if (!isImportBuild && file("mockgrid/build.gradle.kts").isFile) {
    include(":mockgrid")
}
if (providers.gradleProperty("linkpoint.jvmOnly").orNull?.toBoolean() != true) {
    include(":app")
    if (!isImportBuild && file("wear/build.gradle.kts").isFile) {
        include(":wear")
    }
    if (!isImportBuild && file("macrobenchmark/build.gradle.kts").isFile) {
        include(":macrobenchmark")
    }
}
