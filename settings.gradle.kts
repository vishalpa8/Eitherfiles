pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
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

// CI keeps the build cache outside ~/.gradle/caches so it can be saved after every run.
providers.environmentVariable("GRADLE_BUILD_CACHE_DIR").orNull?.let { dir ->
    buildCache {
        local {
            directory = File(dir)
        }
    }
}

rootProject.name = "AetherFiles"

include(":app")
include(":core:model")
include(":core:designsystem")
include(":core:database")
include(":core:storage")
include(":core:operations")
include(":core:indexing")
include(":core:archive")
include(":core:pdf")
include(":core:nearby")
include(":feature:home")
include(":feature:browser")
include(":feature:transfers")
include(":feature:search")
include(":feature:settings")
include(":feature:storage")
include(":feature:viewer")
include(":feature:applock")
