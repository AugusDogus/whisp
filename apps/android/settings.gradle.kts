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

rootProject.name = "whisp"

include(":app")

// Shared Rust core (UniFFI Kotlin bindings + libwhisp_core.so). Populate it with
// packages/whisp-core/scripts/build-android.sh before building.
include(":whisp-core")
project(":whisp-core").projectDir = file("../../packages/whisp-core/android")

// Measures ways to find codes in the live camera (docs/native/camera-code-scanning.md).
include(":camerabench")
