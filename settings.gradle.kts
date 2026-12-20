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
        // GeckoView, the Firefox engine. Only Mozilla groups are looked up here.
        maven("https://maven.mozilla.org/maven2/") { content { includeGroupByRegex("org\\.mozilla.*") } }
        // The Tor program for Android (Guardian Project). Only this one module is looked up here; its helper jar comes from Maven Central.
        maven("https://raw.githubusercontent.com/guardianproject/gpmaven/master") { content { includeModule("info.guardianproject", "tor-android") } }
    }
}
rootProject.name = "Sheer"
include(":app")
