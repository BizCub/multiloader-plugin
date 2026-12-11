package io.github.bizcub.multiloader

import org.gradle.api.file.DuplicatesStrategy
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.jvm.tasks.Jar
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.named
import org.gradle.kotlin.dsl.register
import java.io.File
import java.nio.file.Files

internal fun MultiLoader.registerMergedJarTask() {
    project.tasks.named<Jar>("jar") {
        onlyIf("the root JAR has content beyond the default manifest") {
            val generatedManifest = temporaryDir.resolve("MANIFEST.MF")
            val effectiveManifest = manifest.effectiveManifest
            effectiveManifest.attributes.keys.any { !it.equals("Manifest-Version", ignoreCase = true) } ||
                effectiveManifest.sections.isNotEmpty() ||
                source.any { it != generatedManifest }
        }
    }

    project.tasks.register<Jar>("buildMerged") {
        configureArchive(this)

        project.rootProject.findProject(":forge")?.let { forge ->
            val forgeJarJar = forge.tasks.named<Jar>("jarJar")
            dependsOn(forgeJarJar)
            from(forgeJarJar.flatMap { it.archiveFile }.map { project.zipTree(it.asFile) }) {
                include("META-INF/jarjar/**")
            }
        }

        addLoaderOutputs(this, "main")
    }
}

internal fun MultiLoader.registerExtraJarTasks() {
    getRootExtraSourceSets().forEach { sourceSetName ->
        val taskName = "build${sourceSetName.replaceFirstChar { it.uppercase() }}"
        if (taskName in project.tasks.names) return@forEach

        project.tasks.register<Jar>(taskName) {
            configureArchive(this, "-$sourceSetName")
            addLoaderOutputs(this, sourceSetName)
        }
    }
}

private fun MultiLoader.configureArchive(jar: Jar, suffix: String = "") {
    jar.group = "build"
    jar.archiveFileName.set("${mod.idDashed}-${mod.version}+${mod.mc}$suffix.jar")
    jar.destinationDirectory.set(rootDir.resolve("build/libs/${mod.version}"))
    jar.duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    jar.from(rootDir.resolve("LICENSE"))

    val forgeMixin = project.rootProject.findProject(":forge")
        ?.file("src/main/resources")
        ?.resolve("${mod.idDashed}.forge.mixins.json")
        ?.takeIf { it.exists() }
    val mixin = forgeMixin ?: mixinFile.takeIf { it.exists() }
    if (mixin != null) jar.manifest.attributes["MixinConfigs"] = mixin.name
}

private fun MultiLoader.addLoaderOutputs(jar: Jar, sourceSetName: String) {
    val seen = mutableMapOf<String, File>()
    loaderProjects.forEach { name ->
        val sourceSets = project.rootProject.project(":$name").extensions.getByType<SourceSetContainer>()
        val sourceSet = if (sourceSetName == "main") {
            sourceSets.getByName("main")
        } else {
            sourceSets.findByName(sourceSetName) ?: return@forEach
        }

        jar.dependsOn(":$name:${sourceSet.classesTaskName}")
        jar.from(sourceSet.output.classesDirs) {
            eachFile {
                if (!path.endsWith(".class")) return@eachFile
                val first = seen.putIfAbsent(path, file)
                if (first != null && Files.mismatch(first.toPath(), file.toPath()) != -1L) {
                    jar.logger.warn("[Multiloader] class collision across loaders: $path (from :$name)")
                }
            }
        }
        sourceSet.output.resourcesDir?.let { jar.from(it) }
    }
}
