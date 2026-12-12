plugins {
    java
    id("net.fabricmc.fabric-loom") version "1.19.7"
}

version = "0.16.0"

repositories {
    mavenCentral()
    maven("https://maven.fabricmc.net/")
}

val minecraftVersion = "26.3"
val loaderVersion = "0.20.1"

base {
    archivesName = "mc-ai-mcp-fabric-26.3"
}

loom {
    mods {
        create("mc_ai_mcp") {
            sourceSet(sourceSets.main.get())
        }
    }
}

dependencies {
    minecraft("com.mojang:minecraft:$minecraftVersion")
    // MC 26.x ships unobfuscated: no mappings dependency.
    implementation("net.fabricmc:fabric-loader:$loaderVersion")
    implementation(project(":java:platform-common"))
    implementation(project(":java:core"))
    implementation(libs.jackson.databind)
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(25)
}

// Bundle loader-agnostic logic + core + Jackson classes into the mod jar.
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
