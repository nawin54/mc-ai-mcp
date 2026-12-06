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
include(":java:platform-fabric-1.21.11")
include(":java:platform-fabric-1.21.10")
include(":java:platform-fabric-1.21.9")
include(":java:platform-fabric-1.21.8")
include(":java:platform-fabric-1.21.7")
include(":java:platform-fabric-1.21.6")
include(":java:platform-fabric-1.21.5")
include(":java:platform-fabric-1.21.4")
include(":java:platform-fabric-1.21.3")
include(":java:platform-fabric-1.21.2")
include(":java:platform-neoforge26")
include(":java:platform-neoforge-1.21.11")
include(":java:platform-neoforge-1.21.10")
include(":java:platform-neoforge-1.21.8")
include(":java:platform-neoforge-1.21.5")
include(":java:platform-neoforge-1.21.4")
include(":java:platform-neoforge-1.21.3")
