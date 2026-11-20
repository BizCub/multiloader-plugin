package io.github.bizcub.multiloader

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.initialization.Settings
import org.gradle.api.logging.Logging
import org.gradle.api.plugins.ExtensionAware
import org.gradle.kotlin.dsl.extra

class MultiLoaderPlugin : Plugin<ExtensionAware> {
    override fun apply(target: ExtensionAware) {
        val version = javaClass.`package`.implementationVersion ?: "unknown"

        when (target) {
            is Settings -> {
                Logging.getLogger("multiloader").lifecycle("Running Settings MultiLoader $version")

                target.rootProject.name = target.extra["mod.name"] as String

                val supportedLoaders = listOf("fabric", "forge", "neoforge")
                val selectedLoaders = target.providers.gradleProperty("multiloader.loaders").orNull
                    ?.split(",")?.map { it.trim() } ?: supportedLoaders
                require(selectedLoaders.isNotEmpty() && selectedLoaders.all { it in supportedLoaders }) {
                    "multiloader.loaders must contain a comma-separated selection of fabric, forge, neoforge"
                }
                val loaders = listOf("common") + supportedLoaders.filter { it in selectedLoaders }
                loaders.forEach {
                    target.include(it)
                    target.rootDir.resolve(it).mkdirs()
                }

                target.gradle.allprojects {
                    pluginManager.apply(MultiLoaderPlugin::class.java)
                }
            }
            is Project -> {
                val multiloader = target.extensions.create("multiloader", MultiLoader::class.java, target)
                if (target == target.rootProject) {
                    target.logger.lifecycle("Running MultiLoader $version")
                    multiloader.firstInit()
                } else {
                    multiloader.init()
                }
            }
        }
    }
}
