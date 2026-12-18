package io.github.bizcub.multiloader

import com.fasterxml.jackson.core.util.DefaultIndenter
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter
import com.fasterxml.jackson.core.util.Separators
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import dev.kikugie.fletching_table.extension.FletchingTableExtension
import org.gradle.api.tasks.SourceSetContainer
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

    val icon = iconResourcePath.takeIf { iconFile.exists() }
    val mixin = mixinFile.name.takeIf { hasMixinConfigs }
    if (icon != null || mixin != null) tomlFile.writeText(formatModToml(tomlFile.readText(), icon, mixin))
}

private fun formatModToml(template: String, icon: String?, mixin: String?): String {
    val newline = if ("\r\n" in template) "\r\n" else "\n"
    val result = StringBuilder(template)
    if (icon != null) {
        val authors = template.lastIndexOf(newline + "authors = ")
        val position = if (authors >= 0) authors else template.trimEnd().length
        result.insert(position, "${newline}logoFile = \"$icon\"${newline}iconFile = \"$icon\"")
    }
    if (mixin != null) {
        if (!result.endsWith(newline)) result.append(newline)
        result.append("${newline}[[mixins]]${newline}config = \"$mixin\"$newline")
    }
    return result.toString()
}

internal fun MultiLoader.generateFabricModJson(entrypoints: List<Pair<String, String>>) {
    val jsonFile = generatedResourcesDir.resolve("fabric.mod.json")
    if (!jsonFile.exists()) return

    val classes = analyzeJavaSources(entrypoints)

    val template = jsonFile.readText()
    val mapper = ObjectMapper()
    val json = mapper.readTree(template) as ObjectNode

    val entrypointsKey = json.putObject("entrypoints")
    classes.forEach { (entrypoint, className) ->
        entrypointsKey.withArrayProperty(entrypoint).add(className)
    }

    val mixinsKey = json.putArray("mixins")
    if (hasMixinConfigs) mixinsKey.add(mixinFile.name)

    if (ctMainFile.exists()) json.put("accessWidener", "${mod.idDashed}.ct")
    val metadata = if (iconFile.exists()) json.withIcon(iconResourcePath) else json

    jsonFile.writeText(formatFabricMetadata(mapper, metadata, template))
}

private fun ObjectNode.withIcon(path: String): ObjectNode {
    val result = objectNode()
    for ((key, value) in properties()) {
        if (key == "icon") continue
        result.replace(key, value)
        if (key == "description") result.put("icon", path)
    }
    if (!result.has("icon")) result.put("icon", path)
    return result
}

private fun formatFabricMetadata(mapper: ObjectMapper, json: ObjectNode, template: String): String {
    val newline = if ("\r\n" in template) "\r\n" else "\n"
    val indent = DefaultIndenter("    ", newline)
    val separators = Separators.createDefaultInstance()
        .withObjectFieldValueSpacing(Separators.Spacing.AFTER)
        .withObjectEmptySeparator("")
        .withArrayEmptySeparator("")
    val printer = DefaultPrettyPrinter(separators)
        .withObjectIndenter(indent)
        .withArrayIndenter(indent)
    return mapper.writer(printer).writeValueAsString(json) + if (template.endsWith('\n')) newline else ""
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
