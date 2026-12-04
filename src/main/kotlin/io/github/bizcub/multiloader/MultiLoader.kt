package io.github.bizcub.multiloader

import me.modmuss50.mpp.ModPublishExtension
import me.modmuss50.mpp.platforms.modrinth.ModrinthEnvironment
import net.minecraftforge.gradle.MinecraftExtensionForProject
import org.gradle.api.Project
import org.gradle.api.file.DuplicatesStrategy
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.gradle.api.tasks.Copy
import org.gradle.api.tasks.SourceSet
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.kotlin.dsl.*
import java.io.File

open class MultiLoader(internal val project: Project) {
    interface NeoForgeMutex : BuildService<BuildServiceParameters.None>

    val reps = mutableListOf<Repository>()

    class Repository(val repository: String)

    val deps = mutableListOf<Dependency>()

    class Dependency(val configuration: String, val dependency: String) {
        val id = dependency.split(":")[1]
    }

    val eModules = mutableListOf<Module>()

    class Module(val module: String)

    val mrEnvs by lazy { MREnvs() }

    class MREnvs {
        val clientOnly = ModrinthEnvironment.CLIENT_ONLY
        val serverOnly = ModrinthEnvironment.SERVER_ONLY
        val dedicatedServerOnly = ModrinthEnvironment.DEDICATED_SERVER_ONLY
        val clientAndServer = ModrinthEnvironment.CLIENT_AND_SERVER
        val serverOnlyClientOptional = ModrinthEnvironment.SERVER_ONLY_CLIENT_OPTIONAL
        val clientOnlyServerOptional = ModrinthEnvironment.CLIENT_ONLY_SERVER_OPTIONAL
        val clientOrServerPrefersBoth = ModrinthEnvironment.CLIENT_OR_SERVER_PREFERS_BOTH
        val clientOrServer = ModrinthEnvironment.CLIENT_OR_SERVER
        val singleplayerOnly = ModrinthEnvironment.SINGLEPLAYER_ONLY
    }

    val cfEnvs = CFEnvs()

    class CFEnvs {
        val client = "client"
        val server = "server"
        val both = "both"
    }

    val mod = Mod()

    inner class Mod {
        val mc: String get() = modProp("mc")
        val loader: String get() = project.name
        val id: String get() = modProp("id")
        val idDashed: String get() = id.replace("_", "-")
        val name: String get() = modProp("name")
        val description: String get() = modProp("description")
        val version: String get() = modProp("version")
        val group: String get() = "io.github.bizcub"
        val modrinth: String get() = modProp("modrinth")
        val curseforge: String get() = modProp("curseforge")
        val github: String get() = modProp("github")
        var pubStart: String = "not recorded"
        var pubEnd: String = "not recorded"
    }

    class ClassInfo(val entrypointName: String, val classFilePath: String)

    private val updateDependencies = UpdateDependencies(project, this)
    internal val loaderProjects: List<String>
        get() = listOf("common", "fabric", "forge", "neoforge")
            .filter { project.rootProject.findProject(":$it") != null }
    private val entrypoints = mutableListOf(
        "client" to "net.fabricmc.api.ClientModInitializer",
        "main" to "net.fabricmc.api.ModInitializer",
        "modmenu" to "com.terraformersmc.modmenu.api.ModMenuApi"
    )
    private val badges = mutableListOf<String>()

    internal val rootDir: File get() = project.rootProject.projectDir
    internal val resourcesDir: File get() = project.rootProject.project(":common").file("src/main/resources")
    private val loaderResourcesDir: File get() = project.file("src/main/resources")
    private val buildResourcesDir: File get() = project.file("build/resources/main")
    internal val metadataDirectory: File get() = rootDir.resolve(".gradle/multiloader/metadata/${project.name}")
    internal val generatedResourcesDir: File get() = metadataDirectory.resolve("main")

    internal fun generatedExtraResourcesDir(name: String): File = metadataDirectory.resolve("extra/$name")

    val clientRunFile: File get() = project.rootProject.file("run/client")
    val serverRunFile: File get() = project.rootProject.file("run/server")
    val iconFile: File get() = resourcesDir.resolve("icon.png")
    internal val iconResourcePath: String get() = "assets/${mod.id}/icon.png"
    val mixinFile: File
        get() {
            val loaderSpecific = loaderResourcesDir.resolve("${mod.idDashed}.${mod.loader}.mixins.json")
            return if (loaderSpecific.exists()) loaderSpecific
            else resourcesDir.resolve("${mod.idDashed}.mixins.json")
        }
    val mixinFiles: List<File>
        get() = loaderProjects
            .map { project.rootProject.project(":$it").file("src/main/resources") }
            .flatMap { it.listFiles()?.toList() ?: emptyList() }
            .filter { it.name.startsWith("${mod.idDashed}.") && it.name.endsWith("mixins.json") }

    val hasMixinConfigs: Boolean get() = mixinFile.exists() || mixinFiles.isNotEmpty()
    val ctMainFile: File get() = resourcesDir.resolve("${mod.idDashed}.ct")
    val atBuildFile: File get() = buildResourcesDir.resolve("META-INF/accesstransformer.cfg")

    val isCommon: Boolean get() = project.name == "common"
    val isFabric: Boolean get() = project.name == "fabric"
    val isForge: Boolean get() = project.name == "forge"
    val isNeoForge: Boolean get() = project.name == "neoforge"
    val depLoader: String get() = if (isCommon) "fabric" else mod.loader

    val playerName: String get() = "BizarreCube"
    val playerUUID: String get() = updateDependencies.getPlayerUUIDbyName(playerName)

    fun prop(key: String): String? = project.findProperty(key)?.toString()
    fun modProp(key: String) = prop("mod.$key") as String
    fun getProp(key: String) = prop(propName(key))
    fun setProp(key: String, value: Any?) = value.also { project.extra[propName(key)] = it }
    fun getPropName(key: String) = propName(key)

    private fun propName(key: String) = if (prop("${mod.loader}.$key") != null) "${mod.loader}.$key" else key

    fun firstInit() {
        updateDependencies.createDepFile()
        prepareProjectFiles()
        rootInit()
    }

    fun init() {
        serializeMinecraftArtifactTasks()
        configureLoaderProject(::replayLoaderBlock)
        project.gradle.projectsEvaluated {
            registerAccessConverter()
            generateModMetadata()
            mixinConfigRegistration()
            generateFabricModJson(entrypoints, badges)
        }
    }

    fun configureLoaders(block: MultiLoader.() -> Unit) {
        project.rootProject.extra["multiloader.loaderBlock"] = block
    }

    private fun replayLoaderBlock() {
        val root = project.rootProject
        if (!root.extra.has("multiloader.loaderBlock")) return
        @Suppress("UNCHECKED_CAST")
        val block = root.extra["multiloader.loaderBlock"] as MultiLoader.() -> Unit
        this.block()
    }

    internal val extraModIds = mutableMapOf<String, String>()

    private val extraRunSourceSets = mutableSetOf<String>()

    fun addSourceSet(name: String, modId: String = "") {
        if (modId.isNotEmpty()) extraModIds[name] = modId

        val root = project.rootProject
        @Suppress("UNCHECKED_CAST")
        val set = root.extra.properties["multiloader.extraSourceSets"] as? MutableSet<String>
            ?: mutableSetOf<String>().also { root.extra["multiloader.extraSourceSets"] = it }
        set += name

        val sourceSets = getSourceSets()
        val commonSourceSet = commonSourceSets.findByName(name)
            ?: commonSourceSets.create(name).also { css ->
                css.compileClasspath += commonSourceSets["main"].compileClasspath + commonSourceSets["main"].output
                css.runtimeClasspath += commonSourceSets["main"].runtimeClasspath + commonSourceSets["main"].output
            }

        val extraSourceSet = sourceSets.findByName(name) ?: run {
            val main = sourceSets["main"]
            sourceSets.create(name) {
                compileClasspath += main.compileClasspath + main.output + commonSourceSet.output
                runtimeClasspath += main.runtimeClasspath + main.output + commonSourceSet.output
            }
        }

        if ((!isFabric && !isForge) || !extraRunSourceSets.add(name)) return
        project.dependencies.add("runtimeOnly", extraSourceSet.output)

        if (isFabric) {
            if (commonSourceSet.allSource.files.isNotEmpty()) {
                project.dependencies.add("runtimeOnly", commonSourceSet.output)
            }
        } else {
            val copyCommonExtra = project.tasks.register<Copy>("copy${name.replaceFirstChar { it.uppercase() }}Common") {
                from(commonSourceSet.output)
                into(extraSourceSet.output.resourcesDir!!)
                dependsOn(commonSourceSet.classesTaskName.let { ":common:$it" })
                dependsOn(extraSourceSet.processResourcesTaskName)
                duplicatesStrategy = DuplicatesStrategy.EXCLUDE
            }
            project.tasks.named(extraSourceSet.classesTaskName) { dependsOn(copyCommonExtra) }

            project.extensions.getByType<MinecraftExtensionForProject>().runs.configureEach {
                mods {
                    register(modId.ifEmpty { name }) {
                        source(extraSourceSet)
                    }
                }
            }
        }
    }

    fun setMREnvironment(mrEnv: ModrinthEnvironment) = publishMods {
        modrinth { environment.set(mrEnv) }
    }

    fun setMREnvironment(mrEnv: String) = setMREnvironment(ModrinthEnvironment.valueOf(mrEnv))

    fun setCFEnvironment(cfEnv: String) = publishMods {
        curseforge {
            client.set(cfEnv == cfEnvs.client || cfEnv == cfEnvs.both)
            server.set(cfEnv == cfEnvs.server || cfEnv == cfEnvs.both)
        }
    }

    fun addEntrypoint(entrypointName: String, implementedClassName: String) {
        entrypoints.add(entrypointName to implementedClassName)
    }

    fun addBadges(vararg newBadges: String) {
        badges.addAll(newBadges)
    }

    fun addDependency(
        repository: String = "",
        configuration: String = if (isCommon) "compileOnly" else "implementation",
        vararg configurations: String = arrayOf(),
        dependency: String = "",
        excludedModules: List<String> = listOf(),
        isPublishDepEnabled: Boolean = false,
        isPublishDepRequired: Boolean = false,
        publishProjectId: String = ""
    ) {
        if (repository.isNotEmpty()) {
            reps.add(Repository("https://$repository"))
        }
        if (dependency.isNotEmpty()) {
            val dependencyConfigurations = configurations.ifEmpty { arrayOf(configuration) }
            dependencyConfigurations.forEach { deps.add(Dependency(it, dependency)) }
        }
        if (isPublishDepEnabled) {
            addPublishDep(
                isPublishDepRequired,
                publishProjectId.ifEmpty { deps.last().id }
            )
        }
        excludedModules.forEach { module -> eModules.add(Module(module)) }
    }

    fun getSimpleConfigLibDep(version: String = ""): String {
        return if (version.isEmpty()) {
            "maven.modrinth:simple-config-lib:${getDep("simple-config-lib")}"
        } else {
            "io.github.bizcub:simple-config-lib:${version}+${mod.mc}"
        }
    }

    fun getDep(key: String, useId: Boolean = false): String {
        val dep = updateDependencies.getDep(key, useId)

        if (key == "fabric" && isFabric) {
            project.configurations.matching { it.name.endsWith("implementation", true) }.configureEach {
                resolutionStrategy.force("net.fabricmc:fabric-loader:$dep")
            }
        }

        return dep
    }

    fun addOptionalDependency(
        modrinthProject: String,
        repository: String = "",
        configuration: String = if (isCommon) "compileOnly" else "implementation",
        vararg configurations: String = arrayOf(),
        dependency: String = "maven.modrinth:$modrinthProject",
        excludedModules: List<String> = listOf(),
        isPublishDepEnabled: Boolean = false,
        isPublishDepRequired: Boolean = false,
        publishProjectId: String = modrinthProject
    ) {
        if (isCommon && configurations.ifEmpty { arrayOf(configuration) }.all { it == "runtimeOnly" }) return

        val version = updateDependencies.getOptionalDep(modrinthProject) ?: return
        addDependency(
            repository = repository,
            configuration = configuration,
            configurations = configurations,
            dependency = "$dependency:$version",
            excludedModules = excludedModules,
            isPublishDepEnabled = isPublishDepEnabled,
            isPublishDepRequired = isPublishDepRequired,
            publishProjectId = publishProjectId
        )
    }

    fun isMainCTFileExist(): Boolean = ctMainFile.exists()

    internal val commonSourceSets: SourceSetContainer
        get() = project.rootProject.project(":common").extensions.getByType<SourceSetContainer>()

    internal fun getSourceSets(): SourceSetContainer =
        project.extensions.getByType<SourceSetContainer>()

    internal fun getExtraSourceSets(): List<SourceSet> =
        getSourceSets().filter { it.name != "main" && it.name != "test" }

    internal fun getRootExtraSourceSets(): Set<String> {
        @Suppress("UNCHECKED_CAST")
        return project.rootProject.extra.properties["multiloader.extraSourceSets"] as? Set<String> ?: emptySet()
    }

    internal fun publishMods(block: ModPublishExtension.() -> Unit) {
        project.rootProject.extensions.configure("publishMods", block)
    }

    private fun rootInit() {
        project.pluginManager.apply("base")
        project.pluginManager.apply("me.modmuss50.mod-publish-plugin")
        project.pluginManager.apply("java")

        project.version = "${mod.version}+${mod.mc}"

        registerMergedJarTask()
        configureLocalMavenPublication()
        registerRootTasks(updateDependencies)
        configureModPublication()

        registerPublishConflictCheck(updateDependencies)

        project.gradle.projectsEvaluated {
            registerExtraJarTasks()
            createRunConfiguration()
        }
    }
}
