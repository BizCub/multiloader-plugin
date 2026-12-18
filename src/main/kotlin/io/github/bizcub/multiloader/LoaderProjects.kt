package io.github.bizcub.multiloader

import net.fabricmc.loom.api.LoomGradleExtensionAPI
import net.minecraftforge.gradle.ForgeGradleExtension
import net.minecraftforge.gradle.MinecraftExtensionForProject
import net.minecraftforge.jarjar.gradle.JarJarExtension
import net.neoforged.moddevgradle.dsl.NeoForgeExtension
import org.gradle.api.JavaVersion
import org.gradle.api.file.DuplicatesStrategy
import org.gradle.api.plugins.BasePluginExtension
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.tasks.Copy
import org.gradle.api.tasks.JavaExec
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.kotlin.dsl.*
import org.gradle.language.jvm.tasks.ProcessResources

internal fun MultiLoader.serializeMinecraftArtifactTasks() {
    if (isNeoForge || isForge || isCommon) {
        val mutex = project.gradle.sharedServices.registerIfAbsent(
            "createMinecraftArtifactsMutex",
            MultiLoader.NeoForgeMutex::class.java
        ) {
            maxParallelUsages.set(1)
        }
        project.tasks.named { it == "createMinecraftArtifacts" }.configureEach {
            usesService(mutex)
        }
    }
}

internal fun MultiLoader.configureLoaderProject(replayLoaderBlock: () -> Unit) {
    project.pluginManager.apply("java")
    project.pluginManager.apply("dev.kikugie.fletching-table")

    when {
        isCommon || isFabric -> {
            project.pluginManager.apply("fabric-loom")
            if (ctMainFile.exists())
                project.extensions.getByType<LoomGradleExtensionAPI>().accessWidenerPath = ctMainFile
        }
        isNeoForge -> project.pluginManager.apply("net.neoforged.moddev")
        else -> {
            project.pluginManager.apply("net.minecraftforge.gradle")

            project.pluginManager.apply("net.minecraftforge.jarjar")
            project.extensions.configure<JarJarExtension> { register() }

            project.extensions.getByType<MinecraftExtensionForProject>().runs {
                configureEach {
                    mods {
                        register(mod.id) {
                            source(getSourceSets()["main"])
                        }
                    }
                }
                register("client") { workingDir.set(clientRunFile) }
                register("server") { workingDir.set(serverRunFile) }
            }
        }
    }

    project.rootProject.afterEvaluate {
        replayLoaderBlock()
        applyDependencies()
    }

    project.extensions.getByType(BasePluginExtension::class.java).apply {
        archivesName.set(mod.idDashed)
    }

    project.configure<JavaPluginExtension> {
        val javaVersion = JavaVersion.toVersion(25)
        sourceCompatibility = javaVersion
        targetCompatibility = javaVersion
        toolchain.languageVersion.set(JavaLanguageVersion.of(25))
    }

    addDependency(repository = "api.modrinth.com/maven")

    project.afterEvaluate {
        when {
            isCommon || isFabric -> configureFabric()
            isNeoForge -> configureNeoForge()
            else -> configureForge()
        }
        configureTasks()
    }
}

private fun needsFabricApi(isFabric: Boolean, deps: List<MultiLoader.Dependency>): Boolean =
    isFabric && deps.any { it.id == "simple-config-lib" && it.configuration != "compileOnly" } &&
        deps.none { it.id == "fabric-api" || it.dependency.startsWith("maven.modrinth:P7dR8mSH:") }

private fun MultiLoader.applyDependencies() {
    if (needsFabricApi(isFabric, deps)) {
        addDependency(
            configuration = "runtimeOnly",
            dependency = getFabricApiDep()
        )
    }

    project.repositories {
        for (rep in reps) maven(rep)
        mavenLocal()

        if (isForge) {
            val minecraft = project.extensions.getByType<MinecraftExtensionForProject>()
            val fg = project.extensions.getByType<ForgeGradleExtension>()
            minecraft.mavenizer(this)
            maven(fg.forgeMaven)
            maven(fg.minecraftLibsMaven)
        }
    }

    project.dependencies {
        if (!isCommon && !isForge) add("implementation", project.project(":common"))

        if (isCommon || isFabric) {
            "minecraft"("com.mojang:minecraft:${mod.mc}")
            add(if (isCommon) "compileOnly" else "implementation", "net.fabricmc:fabric-loader:${getDep("fabric")}")
        }

        if (isForge) {
            val minecraft = project.extensions.getByType<MinecraftExtensionForProject>()
            "implementation"(minecraft.dependency("net.minecraftforge:forge:${getDep("forge")}"))

            "runtimeOnly"("io.github.llamalad7:mixinextras-forge:0.5.5")
            "jarJar"("io.github.llamalad7:mixinextras-forge:0.5.5")

            "annotationProcessor"("net.minecraftforge:eventbus-validator:7.0.0")

            val commonMain = commonSourceSets["main"]
            add("compileOnly", commonMain.output)
        }

        for (dep in deps) add(dep.configuration, dep.dependency) {
            for (module in dep.excludedModules) exclude(module)
        }
    }
}

private fun MultiLoader.configureIcon(spec: org.gradle.api.file.CopySpec) {
    val sourceIcon = iconFile
    val resourcePath = iconResourcePath
    spec.eachFile { if (path == "icon.png" && file == sourceIcon) path = resourcePath }
}

private fun MultiLoader.configureTasks() {
    fun configureTask(dependentTask: String, dependencyTask: String) {
        project.tasks.findByName(dependentTask)?.dependsOn(dependencyTask)
    }
    configureTask("validateAccessWidener", "processResources")
    configureTask("createMinecraftArtifacts", "processResources")

    val mainResourcesTask = getSourceSets()["main"].processResourcesTaskName
    project.tasks.withType<ProcessResources>().configureEach {
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE
        val extra = getExtraSourceSets().firstOrNull { it.processResourcesTaskName == name }
        if (name != mainResourcesTask && extra == null) return@configureEach
        if (name == mainResourcesTask) configureIcon(this)

        if (isForge && extra != null) {
            from(generatedResourcesDir) { exclude("META-INF/mods.toml") }
            from(resourcesDir) { exclude("META-INF/mods.toml") }
            from(generatedExtraResourcesDir(extra.name))
        } else {
            from(generatedResourcesDir)
            if (!isCommon) from(resourcesDir)
        }
    }

    project.tasks.matching { it.name == "runClient" || it.name == "runServer" }.configureEach {
        val extras = getExtraSourceSets()
        dependsOn(extras.map { it.classesTaskName })
        dependsOn(extras.mapNotNull { commonSourceSets.findByName(it.name)?.classesTaskName }.map { ":common:$it" })
    }

    project.tasks.withType<JavaExec>().configureEach {
        if (name == "runClient") {
            if (isForge && hasMixinConfigs) args("--mixin.config=${mixinFile.name}")
            args("--username=$playerName", "--uuid=$playerUUID", "--offlineDeveloperMode")
        }
        if (name == "runServer") {
            standardInput = System.`in`
            args("--nogui")
        }
    }
}

private fun MultiLoader.configureFabric() {
    val loom = project.extensions.getByType<LoomGradleExtensionAPI>()

    loom.apply {
        runConfigs {
            getByName("client") { runDirectory.set(clientRunFile) }
            getByName("server") { runDirectory.set(serverRunFile) }
        }
        mods {
            getExtraSourceSets().forEach { ess ->
                create(ess.name) {
                    sourceSet(ess)
                    commonSourceSets.findByName(ess.name)?.let { sourceSet(it) }
                }
            }
        }
    }

    registerCopyCommonResources()
}

private fun MultiLoader.configureForge() {
    val minecraft = project.extensions.getByType<MinecraftExtensionForProject>()
    minecraft.apply {
        mappings("official", mod.mc)
        if (ctMainFile.exists()) accessTransformers.from(atBuildFile)
    }

    val commonMain = commonSourceSets["main"]
    registerCopyCommonResources {
        commonMain.output.classesDirs.forEach { from(it) }
        dependsOn(":common:classes")
    }
}

private fun MultiLoader.registerCopyCommonResources(configure: Copy.() -> Unit = {}) {
    val copyCommon = project.tasks.register<Copy>("copyCommonResources") {
        from(resourcesDir) { configureIcon(this) }
        from(generatedResourcesDir)
        into(getSourceSets()["main"].output.resourcesDir!!)
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE
        configure()
    }

    project.tasks.named("processResources") { finalizedBy(copyCommon) }
    project.tasks.named("classes") { dependsOn(copyCommon) }
}

private fun MultiLoader.configureNeoForge() {
    project.extensions.configure<NeoForgeExtension> {
        version = getDep("neoforge")
        if (ctMainFile.exists()) accessTransformers.from(atBuildFile)
        mods {
            register("main") {
                sourceSet(getSourceSets().named("main").get())
                sourceSet(commonSourceSets["main"])
            }
            getExtraSourceSets().forEach { ess ->
                register(ess.name) {
                    sourceSet(ess)
                    commonSourceSets.findByName(ess.name)?.let { sourceSet(it) }
                }
            }
        }
        runs {
            configureEach { disableIdeRun() }
            register("client") {
                gameDirectory.set(clientRunFile)
                client()
            }
            register("server") {
                gameDirectory.set(serverRunFile)
                server()
            }
        }
    }
}
