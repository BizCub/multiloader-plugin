package io.github.bizcub.multiloader

import org.gradle.api.Project
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

internal class DependencyCache(private val project: Project, private val minecraftVersion: () -> String) {
    private val rootDir = project.rootProject.projectDir
    val file: File = rootDir.resolve(".gradle/multiloader/dependencies.json")
    private val legacyFile = rootDir.resolve("build/multiloader/dependencies.json")

    fun initialize(refresh: Boolean) = synchronized(lock) {
        val exists = file.isFile
        val hasLegacy = legacyFile.isFile
        if (exists && !refresh && !hasLegacy) return@synchronized

        val root = if (exists) read(file) else migrateLegacy()
        if (refresh) root.remove(minecraftVersion())
        if (!exists || refresh) write(root)

        if (hasLegacy) {
            try {
                Files.deleteIfExists(legacyFile.toPath())
            } catch (e: IOException) {
                project.logger.warn("[Multiloader] Could not remove legacy dependency cache: ${legacyFile.path}", e)
            }
        }
    }

    fun get(loader: String, key: String): String? = runCatching {
        read(file).optJSONObject(minecraftVersion())?.optJSONObject(loader)?.opt(key) as? String
    }.getOrNull()

    fun put(loader: String, key: String, value: String) = synchronized(lock) {
        val root = read(file)
        root.objectAt(minecraftVersion()).objectAt(loader).put(key, value)
        write(root)
    }

    fun listKeys(): List<String> {
        val root = runCatching { read(file) }.getOrElse { return emptyList() }
        return entries(root).map { it.description }.toList()
    }

    fun remove(keys: List<String>) = synchronized(lock) {
        if (keys.isEmpty()) {
            project.logger.lifecycle("[Multiloader] No keys provided, nothing to remove.")
            return@synchronized
        }
        if (!file.isFile) {
            project.logger.lifecycle("[Multiloader] dependencies.json not found, nothing to remove.")
            return@synchronized
        }

        val root = read(file)
        val selected = keys.toSet()
        val removed = entries(root).filter { entry ->
            entry.path in selected || "${entry.loader}.${entry.key}" in selected || entry.key in selected
        }.toList()

        if (removed.isEmpty()) {
            project.logger.lifecycle("[Multiloader] No matching keys found: ${keys.joinToString(", ")}")
            return@synchronized
        }

        for (entry in removed) {
            val version = root.getJSONObject(entry.version)
            val loader = version.getJSONObject(entry.loader)
            loader.remove(entry.key)
            if (loader.isEmpty) version.remove(entry.loader)
            if (version.isEmpty) root.remove(entry.version)
        }

        write(root)
        project.logger.lifecycle("[Multiloader] Removed keys:\n${removed.joinToString("\n") { "    ${it.description}" }}")
    }

    fun clear() = synchronized(lock) {
        if (!file.isFile) {
            project.logger.lifecycle("[Multiloader] Cache file not found, nothing to clear.")
            return@synchronized
        }
        write(JSONObject())
        project.logger.lifecycle("[Multiloader] Cache cleared: ${file.path}")
    }

    private fun migrateLegacy(): JSONObject {
        val root = read(legacyFile)
        val mc = minecraftVersion()
        val forge = root.optJSONObject("forge")?.optString("loader").orEmpty()
        val neoForge = root.optJSONObject("neoforge")?.optString("loader").orEmpty()

        listOf("common", "fabric", "forge", "neoforge").forEach { root.remove(it) }
        if (hasLoaderVersion(forge, "$mc-")) {
            migrateLoader(root, mc, "forge", forge)
        }
        if (hasLoaderVersion(neoForge, neoForgeVersionPrefix(mc))) {
            migrateLoader(root, mc, "neoforge", neoForge)
        }
        return root
    }

    private fun migrateLoader(root: JSONObject, version: String, loader: String, value: String) {
        val data = root.objectAt(version).objectAt(loader)
        if (!data.has("loader")) data.put("loader", value)
    }

    private fun hasLoaderVersion(value: String, prefix: String): Boolean =
        value.startsWith(prefix) && value.getOrNull(prefix.length)?.isDigit() == true

    private fun read(source: File): JSONObject {
        if (!source.isFile) return JSONObject()
        val content = source.readText()
        return try {
            if (content.isBlank()) JSONObject() else JSONObject(content)
        } catch (e: JSONException) {
            throw IOException("[Multiloader] Invalid dependency cache: ${source.path}", e)
        }
    }

    private fun write(root: JSONObject) {
        file.parentFile.mkdirs()
        val temp = Files.createTempFile(file.parentFile.toPath(), "dependencies-", ".tmp")
        try {
            Files.writeString(temp, root.toString(4))
            try {
                Files.move(temp, file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp, file.toPath(), REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun JSONObject.objectAt(key: String): JSONObject =
        optJSONObject(key) ?: JSONObject().also { put(key, it) }

    private fun entries(root: JSONObject): Sequence<Entry> = sequence {
        for ((version, loaders) in objects(root)) {
            for ((loader, data) in objects(loaders)) {
                for (key in data.keySet().sorted()) {
                    yield(Entry(version, loader, key, data.get(key).toString()))
                }
            }
        }
    }

    private fun objects(json: JSONObject): List<Pair<String, JSONObject>> =
        json.keySet().sorted().mapNotNull { key -> json.optJSONObject(key)?.let { key to it } }

    private data class Entry(val version: String, val loader: String, val key: String, val value: String) {
        val path: String get() = "$version.$loader.$key"
        val description: String get() = "$path = $value"
    }

    private companion object {
        val lock = Any()
    }
}

internal fun neoForgeVersionPrefix(mc: String): String =
    if (mc.drop(3).contains(".")) "$mc." else "$mc.0."
