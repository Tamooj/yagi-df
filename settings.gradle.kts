rootProject.name = "yagi-df"

pluginManagement {
    repositories {
        google()
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

include(":core")
include(":app")        // Android app
include(":devlog")     // development-only telemetry to the desktop; not part of the released app
