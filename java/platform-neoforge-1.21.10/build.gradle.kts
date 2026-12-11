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
    archivesName = "mc-ai-mcp-neoforge-1.21.10"
}

neoForge {
    version = "21.10.64"
    mods {
        create("mc_ai_mcp") {
            sourceSet(sourceSets.main.get())
        }
    }
}

sourceSets {
    main {
        java.srcDir("../platform-neoforge/src/shared/java")
    }
}

dependencies {
    implementation(project(":java:platform-common"))
    implementation(project(":java:core"))
    implementation(libs.jackson.databind)
}

// NeoForge/neoform pins jackson 2.13.4.x strictly on older MC; align compile classpath.
configurations.matching { it.name == "compileClasspath" }.configureEach {
    resolutionStrategy.force("com.fasterxml.jackson.core:jackson-databind:2.13.4.2", "com.fasterxml.jackson.core:jackson-core:2.13.4", "com.fasterxml.jackson.core:jackson-annotations:2.13.4")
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
tasks.jar {
    from(commonMainOutput)
    from(coreMainOutput)
}
