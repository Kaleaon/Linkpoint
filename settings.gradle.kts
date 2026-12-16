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
val isImportBuild =
    providers.gradleProperty("linkpoint.importBuild").orNull?.toBoolean() == true
include(":core")
if (!isImportBuild && file("mockgrid/build.gradle.kts").isFile) {
    include(":mockgrid")
}
if (providers.gradleProperty("linkpoint.jvmOnly").orNull?.toBoolean() != true) {
    include(":app")
}
