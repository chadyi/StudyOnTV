pluginManagement {
    repositories {
        google()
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

rootProject.name = "StudyOnTV"
include(":app", ":legacy", ":parent", ":host-api", ":runtime", ":runtime-pack", ":parent-host-api", ":parent-runtime", ":parent-runtime-pack")
