pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "0.10.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven {
            url = uri("https://jitpack.io")
            content {
                includeModule("com.github.simonnorberg", "dmach-externals")
            }
        }
    }
}

rootProject.name = "dmach"
include(":app")
if (providers.gradleProperty("dmachLegacyPd").orNull != "true" ||
    providers.gradleProperty("dmachSourcePd").orNull == "true"
) {
    include(":pd53")
}
