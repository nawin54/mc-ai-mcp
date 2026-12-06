plugins {
    java
    id("com.gradleup.shadow") version "9.6.1"
}

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

base {
    archivesName = "mc-ai-mcp-paper-1.16.5"
}

sourceSets {
    main {
        java.srcDir("../platform-paper/src/shared/java")
    }
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

dependencies {
    implementation(project(":java:core"))
    implementation(project(":java:platform-common"))
    implementation(libs.jackson.databind)
    compileOnly("com.destroystokyo.paper:paper-api:1.16.5-R0.1-SNAPSHOT")
}

tasks.compileJava {
    options.release.set(17)
}
