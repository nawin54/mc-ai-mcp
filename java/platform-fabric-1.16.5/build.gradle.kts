plugins {
    java
    id("fabric-loom") version "1.19.7"
}

version = "0.13.0"

repositories {
    mavenCentral()
    maven("https://maven.fabricmc.net/")
}

val minecraftVersion = "1.16.5"
val loaderVersion = "0.16.5"
val fabricApiVersion = "0.42.0+1.16"
val yarnVersion = "1.16.5+build.10"

base {
    archivesName = "mc-ai-mcp-fabric-1.16.5"
}

dependencies {
    minecraft("com.mojang:minecraft:$minecraftVersion")
    mappings("net.fabricmc:yarn:$yarnVersion:v2")
    modImplementation("net.fabricmc:fabric-loader:$loaderVersion")
    modImplementation("net.fabricmc.fabric-api:fabric-api:$fabricApiVersion")
    implementation(project(":java:platform-common"))
    implementation(project(":java:core"))
    implementation(libs.jackson.databind)
    compileOnly("org.slf4j:slf4j-api:1.7.36")
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

tasks.compileJava {
    options.release.set(17)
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
    bundledLibs("org.slf4j:slf4j-api:1.7.36")
    bundledLibs("org.slf4j:slf4j-simple:1.7.36")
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
