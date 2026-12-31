pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        // Google's official Maven Central mirror avoids HTTP 429 rate-limits on shared CI/cloud IPs.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}

rootProject.name = "AegisDive"

include(
    ":core-safety",
    ":core-engine",
    ":core-ai",
    ":core-voice",
    ":core-overlay",
    ":core-memory",
    ":feature-onboarding",
    ":app",
    ":test-sandbox",
)
