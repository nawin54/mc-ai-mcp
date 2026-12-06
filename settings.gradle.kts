pluginManagement {
    repositories {
        maven("https://maven.fabricmc.net/")
        maven("https://maven.neoforged.net/releases")
        gradlePluginPortal()
    }
}

rootProject.name = "mc-ai-mcp"
include(":java:core")
include(":java:platform-common")
include(":java:platform-paper")
include(":java:platform-fabric")
include(":java:platform-neoforge")
include(":java:platform-fabric26")
include(":java:platform-fabric-1.21.X")
include(":java:platform-neoforge26")
include(":java:platform-neoforge-1.21.X")
