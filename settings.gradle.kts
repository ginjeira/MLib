pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    // Repositories are declared once here. Dependency verification is enabled by
    // committing gradle/verification-metadata.xml generated with
    // `./gradlew --write-verification-metadata sha256 help` (see docs/build.md).
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "MLib"

include(":desktop")
include(":server")
if (!providers.gradleProperty("desktopOnly").orElse("false").get().toBoolean()) include(":app")
