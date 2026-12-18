pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("androidx\\..*")
                includeGroup("com.google.testing.platform")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("androidx\\..*")
                includeGroup("com.google.testing.platform")
                includeGroup("com.google.ai.edge.litert")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "camera-match"
include(":game-core", ":protocol", ":authority", ":transport", ":simulation", ":dedicated")
if (providers.gradleProperty("serverOnly").map(String::toBoolean).getOrElse(false)) {
    rootProject.buildFileName = "build.server.gradle.kts"
} else {
    include(":app", ":camera", ":vision", ":presentation", ":lan")
}
