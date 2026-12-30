pluginManagement {
    includeBuild("build-logic")
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "self-accounting"

// The owner's spring-platform library (group hu.gergoimre.platform) comes from Maven Central like
// everything else. To build against a library version that is not on Central (yet), publish it to
// ~/.m2 with the library's `./gradlew publishToMavenLocal` (0.0.0-SNAPSHOT unless -PreleaseVersion is
// given), set `platform` in gradle/libs.versions.toml to that version and pass
// -PplatformRepository=mavenLocal: the group then comes from ~/.m2 only. The Docker build never does.
val platformRepository = providers.gradleProperty("platformRepository").getOrElse("mavenCentral")
if (platformRepository != "mavenCentral" && platformRepository != "mavenLocal") {
    throw GradleException("platformRepository must be mavenCentral or mavenLocal, not '$platformRepository'")
}

dependencyResolutionManagement {
    repositories {
        if (platformRepository == "mavenLocal") {
            exclusiveContent {
                forRepository { mavenLocal() }
                filter { includeGroup("hu.gergoimre.platform") }
            }
        }
        mavenCentral()
    }
}

include("core", "nav", "app")
