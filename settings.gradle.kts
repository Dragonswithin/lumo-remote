// Gradle settings for Lumo Remote, the phone-only SmartCast remote: plugin and
// dependency repositories, and the single :app module.
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "lumo-remote"
include(":app")
