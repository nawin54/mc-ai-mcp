plugins {
    java
    id("fabric-loom") version "1.19.7"
}

version = "0.13.0"

repositories {
    mavenCentral()
    maven("https://maven.fabricmc.net/")
}

val minecraftVersion = "1.21.11"
val loaderVersion = "0.20.1"
val fabricApiVersion = "0.141.7+1.21.11"
val yarnVersion = "1.21.11+build.6"

base {
    archivesName = "mc-ai-mcp-fabric-1.21.11"
}

sourceSets {
    main {
        java.srcDir("../platform-fabric/src/shared/java")
    }
}

dependencies {
    minecraft("com.mojang:minecraft:$minecraftVersion")
    mappings("net.fabricmc:yarn:$yarnVersion:v2")
    modImplementation("net.fabricmc:fabric-loader:$loaderVersion")
    modImplementation("net.fabricmc.fabric-api:fabric-api:$fabricApiVersion")
    implementation(project(":java:platform-common"))
    implementation(project(":java:core"))
    implementation(libs.jackson.databind)
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

evaluationDependsOn(":java:platform-common")
evaluationDependsOn(":java:core")
val commonMainOutput = project(":java:platform-common").extensions
    .getByType(SourceSetContainer::class.java).getByName("main").output
val coreMainOutput = project(":java:core").extensions
    .getByType(SourceSetContainer::class.java).getByName("main").output
val bundledLibs = configurations.create("bundledLibs")
dependencies {
    bundledLibs(libs.jackson.databind)
}
val bundledTrees = provider { bundledLibs.files.map { zipTree(it) } }
tasks.jar {
    from(commonMainOutput)
    from(coreMainOutput)
    from(bundledTrees) {
        exclude("META-INF/**")
        exclude("module-info.class")
    }
}
