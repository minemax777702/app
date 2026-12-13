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
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // CI retries use a fixed Google-hosted mirror of Maven Central.
        // Select it instead of Central so Gradle resolves metadata and artifacts from one repository.
        if (providers.environmentVariable("BUYLIST_MAVEN_CENTRAL_MIRROR").orNull == "google") {
            maven {
                name = "GoogleHostedMavenCentral"
                url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
            }
        } else {
            mavenCentral()
        }
    }
}

rootProject.name = "Список покупок"
include(":app")
