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
import java.lang.module.ModuleDescriptor.Version

open class MultiLoader(internal val project: Project) {
    interface NeoForgeMutex : BuildService<BuildServiceParameters.None>

    val reps = mutableListOf<String>()

    val deps = mutableListOf<Dependency>()

    class Dependency(val configuration: String, val dependency: String, val excludedModules: List<String>) {
        val id = dependency.split(":")[1]
    }

    internal val rootLoader: MultiLoader
        get() = project.rootProject.extensions.getByType<MultiLoader>()
    private var loaderBlock: (MultiLoader.() -> Unit)? = null
    private val extraSourceSets = mutableSetOf<String>()
    internal val urlCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    internal val publishDeps = mutableSetOf<String>()
    internal var publishCheckDone = false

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
        val modrinth: String get() = modProp("modrinth")
        val curseforge: String get() = modProp("curseforge")
        val github: String get() = modProp("github")
    }

    private val updateDependencies = UpdateDependencies(project, this)
    internal val loaderProjects: List<String>
        get() = (listOf("common") + supportedLoaders)
            .filter { project.rootProject.findProject(":$it") != null }
    private val entrypoints = listOf(
        "client" to "net.fabricmc.api.ClientModInitializer",
        "main" to "net.fabricmc.api.ModInitializer",
        "modmenu" to "com.terraformersmc.modmenu.api.ModMenuApi"
    )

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
    val playerUUID: String get() = "686194b7-329b-43e3-9ce4-f8fe0dab43e0"

    fun prop(key: String): String? = project.findProperty(key)?.toString()
    fun modProp(key: String) = prop("mod.$key") as String
    fun getProp(key: String) = prop(getPropName(key))
    fun getPropName(key: String) = if (prop("${mod.loader}.$key") != null) "${mod.loader}.$key" else key

    fun firstInit() {
        updateDependencies.cache.initialize(updateDependencies.isUpdateEnabled)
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
            generateFabricModJson(entrypoints)
        }
    }

    fun configureLoaders(block: MultiLoader.() -> Unit) {
        rootLoader.loaderBlock = block
    }

    private fun replayLoaderBlock() {
        rootLoader.loaderBlock?.invoke(this)
    }

    private val extraRunSourceSets = mutableSetOf<String>()

    fun addSourceSet(name: String) {
        rootLoader.extraSourceSets += name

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
                    register(extraSourceSet.name) {
                        source(extraSourceSet)
                    }
                }
            }
        }
    }

    fun setMREnvironment(mrEnv: ModrinthEnvironment) = publishMods {
        modrinth { environment.set(mrEnv) }
    }

    fun setCFEnvironment(cfEnv: String) = publishMods {
        curseforge {
            client.set(cfEnv == cfEnvs.client || cfEnv == cfEnvs.both)
            server.set(cfEnv == cfEnvs.server || cfEnv == cfEnvs.both)
        }
    }

    fun addDependency(
        repository: String = "",
        configuration: String = if (isCommon) "compileOnly" else "implementation",
        dependency: String = "",
        excludedModules: List<String> = listOf(),
        isPublishDepEnabled: Boolean = false,
        isPublishDepRequired: Boolean = false,
        publishProjectId: String = "",
        modrinthProject: String = ""
    ) {
        require(dependency.isEmpty() || modrinthProject.isEmpty()) {
            "Specify either dependency or modrinthProject"
        }
        val coordinates = if (modrinthProject.isEmpty()) dependency else {
            require(modrinthProject.isNotBlank()) { "Modrinth project ID cannot be blank" }
            "maven.modrinth:$modrinthProject:${getDep(modrinthProject)}"
        }
        val resolvedRepository = repository.ifEmpty {
            if (coordinates.startsWith("com.terraformersmc:modmenu:")) "maven.terraformersmc.com/releases" else ""
        }
        if (resolvedRepository.isNotEmpty()) {
            reps.add("https://$resolvedRepository")
        }
        if (coordinates.isNotEmpty()) {
            deps.add(Dependency(configuration, coordinates, excludedModules.toList()))
        }
        if (isPublishDepEnabled) {
            addPublishDep(
                isPublishDepRequired,
                publishProjectId.ifEmpty { deps.last().id }
            )
        }
    }

    fun getFabricApiDep(version: String = getDep("fabric-api")): String =
        "net.fabricmc.fabric-api:fabric-api:$version"

    fun getModMenuDep(version: String = getDep("modmenu")): String =
        "com.terraformersmc:modmenu:$version"

    fun getSimpleConfigLibDep(): String {
        val repository = System.getProperty("maven.repo.local")
            ?: File(System.getProperty("user.home"), ".m2/repository").path
        val directory = File(repository, "io/github/bizcub/simple-config-lib")
        val suffix = "+${mod.mc}"
        val numericVersion = Regex("""\d+(?:\.\d+)*""")
        val version = directory.listFiles().orEmpty().asSequence()
            .filter { it.name.endsWith(suffix) && it.resolve("simple-config-lib-${it.name}.jar").isFile }
            .map { it.name.removeSuffix(suffix) }
            .filter { numericVersion.matches(it) }
            .maxByOrNull(Version::parse)
            ?: error("No Simple Config Lib for Minecraft ${mod.mc} found in $directory")
        return getSimpleConfigLibDep(version)
    }

    fun getSimpleConfigLibDep(version: String): String {
        require(version.isNotBlank()) { "Simple Config Lib version is required" }
        return "io.github.bizcub:simple-config-lib:${version}+${mod.mc}"
    }

    fun getDep(key: String): String {
        val dep = updateDependencies.getDep(key)

        if (key == "fabric" && isFabric) {
            project.configurations.matching { it.name.endsWith("implementation", true) }.configureEach {
                resolutionStrategy.force("net.fabricmc:fabric-loader:$dep")
            }
        }

        return dep
    }

    fun addOptionalDependency(
        modrinthProject: String,
        configuration: String = "runtimeOnly"
    ) {
        if (isCommon && configuration == "runtimeOnly") return

        val version = updateDependencies.getOptionalDep(modrinthProject) ?: return
        addDependency(
            configuration = configuration,
            dependency = "maven.modrinth:$modrinthProject:$version"
        )
    }

    internal val commonSourceSets: SourceSetContainer
        get() = project.rootProject.project(":common").extensions.getByType<SourceSetContainer>()

    internal fun getSourceSets(): SourceSetContainer =
        project.extensions.getByType<SourceSetContainer>()

    internal fun getExtraSourceSets(): List<SourceSet> =
        getSourceSets().filter { it.name != "main" && it.name != "test" }

    internal fun getRootExtraSourceSets(): Set<String> = rootLoader.extraSourceSets

    internal fun publishMods(block: ModPublishExtension.() -> Unit) {
        project.rootProject.extensions.configure("publishMods", block)
    }

    private fun rootInit() {
        project.pluginManager.apply("me.modmuss50.mod-publish-plugin")
        project.pluginManager.apply("java")

        project.version = "${mod.version}+${mod.mc}"

        registerMergedJarTask()
        configureLocalMavenPublication()
        registerRootTasks(updateDependencies.cache)
        configureModPublication()

        registerPublishConflictCheck(updateDependencies)

        project.gradle.projectsEvaluated {
            registerExtraJarTasks()
            createRunConfiguration()
        }
    }
}
