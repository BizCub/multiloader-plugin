package io.github.bizcub.multiloader

import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.jvm.tasks.Jar
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.named
import org.gradle.kotlin.dsl.register

internal fun MultiLoader.configureLocalMavenPublication() {
    project.pluginManager.apply("maven-publish")
    val mergedJar = project.tasks.named<Jar>("buildMerged")
    project.extensions.configure<PublishingExtension> {
        publications.register<MavenPublication>("multiloaderLocal") {
            groupId = "io.github.bizcub"
            artifactId = mod.idDashed
            version = "${mod.version}+${mod.mc}"
            artifact(mergedJar)
        }
    }
}
