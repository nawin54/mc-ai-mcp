plugins {
    java
    id("net.neoforged.moddev") version "2.0.149"
}

version = "0.14.0"

repositories {
    mavenCentral()
    maven("https://maven.neoforged.net/releases")
}

base {
    archivesName = "mc-ai-mcp-neoforge-1.21.1"
}

neoForge {
    version = "21.1.77"
    mods {
        create("mc_ai_mcp") {
            sourceSet(sourceSets.main.get())
        }
    }
}

dependencies {
    implementation(project(":java:platform-common"))
    implementation(project(":java:core"))
    implementation(libs.jackson.databind)
}

sourceSets {
    main {
        java.srcDir("src/shared/java")
    }
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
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
