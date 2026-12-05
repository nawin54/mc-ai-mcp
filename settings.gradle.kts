pluginManagement {
    repositories {
        maven("https://maven.fabricmc.net/")
        gradlePluginPortal()
    }
}

rootProject.name = "mc-ai-mcp"
include(":java:core")
include(":java:platform-common")
include(":java:platform-paper")
include(":java:platform-fabric")
