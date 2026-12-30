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

rootProject.name = "FlowCam"

include(":app")

// Core modules
include(":core:common")
include(":core:animation")
include(":core:designsystem")
include(":core:datastore")
include(":core:database")
include(":core:camera")
include(":core:graphics")

// Feature modules
include(":feature:capture")
include(":feature:filter")
include(":feature:instantfilm")
include(":feature:gallery")
include(":feature:coverflow")
include(":feature:photowall")
include(":feature:settings")
