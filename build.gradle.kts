plugins {
    `kotlin-dsl`
    id("com.gradle.plugin-publish") version "2.2.1"
}

group = "io.github.bizcub"
version = "0.11.4"

tasks.jar {
    manifest {
        attributes["Implementation-Version"] = project.version
    }
}

repositories {
    mavenCentral()
    gradlePluginPortal()
    maven("https://maven.kikugie.dev/snapshots")

    maven("https://maven.fabricmc.net")
    maven("https://maven.minecraftforge.net")
    maven("https://maven.neoforged.net/releases")
}

dependencies {
    implementation("me.modmuss50:mod-publish-plugin:2.2.1")
    implementation("dev.kikugie:fletching-table:0.1.0-alpha.23")

    implementation("net.fabricmc:fabric-loom:1.19.7")
    implementation("net.minecraftforge:forgegradle:7.0.41")
    implementation("net.minecraftforge.jarjar:net.minecraftforge.jarjar.gradle.plugin:0.2.3")
    implementation("net.neoforged.moddev:net.neoforged.moddev.gradle.plugin:2.0.149")

    implementation("org.json:json:20260814")
    implementation("com.github.javaparser:javaparser-symbol-solver-core:3.28.2")
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-toml:2.23.0")
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin:2.23.0")
}

gradlePlugin {
    website = "https://github.com/BizCub/multiloader-plugin"
    vcsUrl = "https://github.com/BizCub/multiloader-plugin.git"
    plugins {
        create("multiloader") {
            id = "io.github.bizcub.multiloader"
            displayName = "Multiloader Plugin"
            description = "A Gradle plugin for single-version multi-loader Minecraft mods"
            tags = listOf("multiloader", "multi-platform", "minecraft-modding")
            implementationClass = "io.github.bizcub.multiloader.MultiLoaderPlugin"
        }
    }
}
