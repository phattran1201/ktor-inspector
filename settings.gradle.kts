pluginManagement {
  repositories {
    google()
    mavenCentral()
    gradlePluginPortal()
  }
}

dependencyResolutionManagement {
  repositories {
    google()
    mavenCentral()
  }
}

// Not "ktor-inspector": the root and its :ktor-inspector module would clash in a consumer's typesafe project accessors.
rootProject.name = "ktor-inspector-root"
include(":ktor-inspector")
