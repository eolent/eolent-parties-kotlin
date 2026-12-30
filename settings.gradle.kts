pluginManagement { includeBuild("build-logic") }

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        mavenCentral()
        // The nightly build against the kernel's main: the kernel built from a checkout, published to a folder
        // (-Peolent.repository=<folder>); only a project that names the folder looks there.
        providers.gradleProperty("eolent.repository").orNull?.let { maven { url = uri(it) } }
    }
}

rootProject.name = "eolent-parties-kotlin"

include(":parties:eolent-parties-domain")
include(":parties:eolent-parties-contracts")
include(":parties:eolent-parties-application")
include(":parties:eolent-parties-infrastructure")
include(":parties:eolent-parties-api")
include(":parties:eolent-parties-load")
include(":parties:eolent-parties")
