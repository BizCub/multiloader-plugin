package io.github.bizcub.multiloader

import com.fasterxml.jackson.dataformat.toml.TomlMapper
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import dev.kikugie.fletching_table.extension.FletchingTableExtension
import org.gradle.api.tasks.SourceSetContainer
import org.json.JSONArray
import org.json.JSONObject
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.the

internal fun MultiLoader.registerAccessConverter() {
    val ft = project.extensions.getByType<FletchingTableExtension>()
    val main = project.the<SourceSetContainer>().getByName("main")

    ft.apply {
        accessConverter.register(main) {
            add("${mod.idDashed}.ct")
        }
    }
}

internal fun MultiLoader.generateModMetadata() {
    project.delete(metadataDirectory)

    val changeMap = mapOf(
        "id" to mod.id,
        "name" to mod.name,
        "description" to mod.description,
        "version" to "${mod.version}+${mod.mc}",
        "modrinth" to mod.modrinth,
        "github" to mod.github,
        "author" to "Bizarre Cube",
        "license" to "MIT"
    )

    fun getChangedResource(resource: String, escapeNewLines: Boolean = false, values: Map<String, String> = changeMap): String {
        var changed = getResource(resource)
        values.forEach { (k, v) ->
            val value = if (escapeNewLines && k == "description") v.replace("\n", "\\n") else v
            changed = changed.replace($$"${$${k}}", value)
        }
        return changed
    }

    fun process(fileName: String, path: String = "", escapeNewLines: Boolean = false, template: String = fileName) {
        if (!resourcesDir.resolve(path).resolve(fileName).exists()) {
            generatedResourcesDir.resolve(path).mkdirs()
            generatedResourcesDir.resolve(path).resolve(fileName)
                .writeText(getChangedResource("mod/$template", escapeNewLines))
        }
    }

    when {
        isFabric   -> process("fabric.mod.json", escapeNewLines = true)
        isForge    -> {
            process("pack.mcmeta")
            process("mods.toml", "META-INF")
            getExtraSourceSets().forEach { ess ->
                val dir = generatedExtraResourcesDir(ess.name).resolve("META-INF")
                dir.mkdirs()
                val content = getChangedResource("mod/mods.toml", values = changeMap + ("id" to ess.name))
                dir.resolve("mods.toml").writeText(content)
            }
        }
        isNeoForge -> process("neoforge.mods.toml", "META-INF", template = "mods.toml")
    }
}

internal fun MultiLoader.mixinConfigRegistration() {
    val tomlFile = when {
        isForge -> generatedResourcesDir.resolve("META-INF/mods.toml")
        isNeoForge -> generatedResourcesDir.resolve("META-INF/neoforge.mods.toml")
        else -> return
    }
    if (!tomlFile.exists()) return

    val mapper = TomlMapper()

    @Suppress("UNCHECKED_CAST")
    val data = mapper.readValue(tomlFile, MutableMap::class.java) as MutableMap<String, Any>

    @Suppress("UNCHECKED_CAST")
    val mods =
        data.getOrPut("mods") { mutableListOf<MutableMap<String, Any>>() } as MutableList<MutableMap<String, Any>>
    if (iconFile.exists()) {
        mods[0]["logoFile"] = iconResourcePath
        mods[0]["iconFile"] = iconResourcePath
    }

    if (hasMixinConfigs) data["mixins"] = listOf(mapOf("config" to mixinFile.name))

    mapper.writeValue(tomlFile, data)
}

internal fun MultiLoader.generateFabricModJson(entrypoints: List<Pair<String, String>>) {
    val jsonFile = generatedResourcesDir.resolve("fabric.mod.json")
    if (!jsonFile.exists()) return

    val classes = analyzeJavaSources(entrypoints)

    val json = JSONObject(jsonFile.readText())

    val entrypointsKey = JSONObject()
    json.put("entrypoints", entrypointsKey)
    classes.forEach { (entrypoint, className) ->
        entrypointsKey.append(entrypoint, className)
    }

    val mixinsKey = JSONArray()
    json.put("mixins", mixinsKey)
    if (hasMixinConfigs) mixinsKey.put(mixinFile.name)

    if (ctMainFile.exists()) json.put("accessWidener", "${mod.idDashed}.ct")
    if (iconFile.exists()) json.put("icon", iconResourcePath)

    jsonFile.writeText(json.toString(4))
}

private fun MultiLoader.analyzeJavaSources(entrypoints: List<Pair<String, String>>): List<Pair<String, String>> {
    StaticJavaParser.setConfiguration(
        ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
    )

    val result = mutableListOf<Pair<String, String>>()

    val fabricSources = project.rootProject.file("fabric/src/main/java")
    if (!fabricSources.exists()) return result

    fabricSources.walkTopDown()
        .filter { it.isFile && it.extension == "java" }
        .forEach { file ->
            try {
                val cu = StaticJavaParser.parse(file)
                val pkg = cu.packageDeclaration.map { it.name.asString() }.orElse("")

                val imports = cu.imports
                    .filter { !it.isStatic }
                    .associate { it.name.asString().substringAfterLast('.') to it.name.asString() }

                fun resolveType(typeName: String): String =
                    if (typeName.contains('.')) typeName
                    else imports[typeName] ?: if (pkg.isNotEmpty()) "$pkg.$typeName" else typeName

                fun fullClassName(cls: ClassOrInterfaceDeclaration): String {
                    val names = mutableListOf<String>()
                    var c: ClassOrInterfaceDeclaration? = cls
                    while (c != null) {
                        names.add(0, c.nameAsString)
                        c = c.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
                    }
                    val classPart = names.joinToString("$")
                    return if (pkg.isNotEmpty()) "$pkg.$classPart" else classPart
                }

                cu.findAll(ClassOrInterfaceDeclaration::class.java)
                    .filter { !it.isInterface }
                    .mapNotNull { cls ->
                        val implemented = cls.implementedTypes.map { resolveType(it.nameWithScope) }
                        entrypoints.firstOrNull { it.second in implemented }?.let { (entryName, _) ->
                            entryName to fullClassName(cls)
                        }
                    }
                    .forEach { result.add(it) }
            } catch (e: Exception) {
                val shortMessage = e.message
                    ?.substringBefore("Problem stacktrace :")
                    ?.trim()
                    ?: e.javaClass.simpleName
                project.logger.warn("Multiloader: failed to parse Java source '${file.path}', skipping it: $shortMessage")
            }
        }

    return result
}
