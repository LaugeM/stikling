pluginManagement {
    repositories {
        google()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "Stikling"
include(":app", ":core", ":storage", ":storage-contract")

// The live sync test needs a running API, so it only exists when -Pstikling.live names one.
if (providers.gradleProperty("stikling.live").isPresent) include(":live-sync")
