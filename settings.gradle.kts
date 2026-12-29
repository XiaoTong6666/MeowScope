pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com[.]android.*")
                includeGroupByRegex("com[.]google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "meowscope"

include(":app", ":script-api", ":script-bundle", ":script-runtime", ":test-target")
include(":lsp-api")

include(":script-lookup")

include(":lsp-service", ":script-protocol")

include(":test-secondary")
include(":script-compiler")

include(":script-native")

include(":lsp-api-checks")
include(":native-compiler-plugin")
