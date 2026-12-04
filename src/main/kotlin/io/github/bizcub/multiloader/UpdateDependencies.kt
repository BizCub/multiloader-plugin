package io.github.bizcub.multiloader

import org.gradle.api.GradleException
import org.gradle.api.Project
import org.json.JSONArray
import org.json.JSONObject
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.net.HttpURLConnection
import java.net.URI
import javax.xml.parsers.DocumentBuilderFactory

class UpdateDependencies(val project: Project, val ml: MultiLoader) {
    val mod = ml.mod
    private val cache = DependencyCache(project) { mod.mc }
    val file = cache.file
    val filePath = file.parentFile
    val isUpdateEnabled = ml.prop("multiloader.enableDependenciesUpdate") == "true"

    private fun downloadDependency(key: String, useId: Boolean, message: String): String {
        println("[Multiloader] Downloading dependency '$key'$message ...")

        val version = when (key) {
            "fabric" -> fabric()
            "forge" -> forge()
            "neoforge" -> neoForge()
            else -> findModrinthDependency(key, useId)
                ?: throw GradleException(
                    "[Multiloader] Dependency '$key' not found on Modrinth " +
                            "and no fallback property '${ml.getPropName(key)}' is defined"
                )
        }
        addToConfig(cacheKey(key), version)
        return version
    }

    fun getDep(key: String, useId: Boolean = false): String {
        if (isUpdateEnabled) {
            return downloadDependency(key, useId, "")
        }
        val configValue = getConfigValue(ml.depLoader, cacheKey(key))
        return configValue ?: downloadDependency(key, useId, ", because it was not found in the config")
    }

    fun getOptionalDep(key: String): String? {
        val loader = ml.depLoader
        if (!isUpdateEnabled) getConfigValue(loader, key)?.let { return it }

        val version = findModrinthDependency(key, false)
        if (version == null) {
            project.logger.lifecycle(
                "[Multiloader] Skipping optional dependency '$key': no version for Minecraft ${mod.mc} on $loader."
            )
        } else {
            addToConfig(key, version)
        }
        return version
    }

    private fun findModrinthDependency(key: String, useId: Boolean): String? =
        getLastModrinthVersion(key, useId).takeUnless { it == "not_found" } ?: ml.getProp(key)

    private fun cacheKey(key: String): String = when (key) {
        "fabric", "forge", "neoforge" -> "loader"
        else -> key
    }

    companion object {
        private val urlCache = HashMap<String, String>()
    }

    private fun fetch(url: String): String = urlCache.getOrPut(url) {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 5000
            connection.readTimeout = 5000
            connection.setRequestProperty("User-Agent", "BizCub/multiloader-plugin")
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    fun getLastModrinthVersion(id: String, useId: Boolean = false): String {
        val json = JSONArray(fetch("https://api.modrinth.com/v2/project/$id/version"))

        val advancedSearch = ml.prop("multiloader.enableAdvancedVersionSearch") == "true"
        val versionKey = if (useId) "id" else "version_number"
        val loader = ml.depLoader
        val minecraftVersion = mod.mc

        for (index in 0 until json.length()) {
            val version = json.getJSONObject(index)
            val matchesVersion = version.getJSONArray("game_versions").any { gameVersion ->
                gameVersion == minecraftVersion || (advancedSearch && minecraftVersion.contains("$gameVersion."))
            }
            if (matchesVersion && version.getJSONArray("loaders").any { it == loader }) {
                return version.getString(versionKey)
            }
        }
        return "not_found"
    }

    fun getModrinthLatestVersion(id: String, token: String): Pair<String, String>? {
        return try {
            val url = "https://api.modrinth.com/v2/project/$id/version"
            val connection = URI(url).toURL().openConnection() as HttpURLConnection
            val response = try {
                connection.connectTimeout = 10_000
                connection.readTimeout = 10_000
                if (token.isNotBlank()) connection.setRequestProperty("Authorization", token)
                connection.setRequestProperty("User-Agent", "BizCub/multiloader-plugin")

                if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
                connection.inputStream.bufferedReader().use { it.readText() }
            } finally {
                connection.disconnect()
            }

            val json = JSONArray(response)
            if (json.isEmpty) return null

            val obj = json.getJSONObject(0)
            val version = obj.optString("version_number")
            if (version.isBlank()) return null

            version to obj.optString("changelog")
        } catch (e: Exception) {
            project.logger.lifecycle("[Multiloader] Failed to fetch Modrinth versions for conflict check: ${e.message}")
            null
        }
    }

    fun getPlayerUUIDbyName(name: String): String {
        val url = "https://api.mojang.com/users/profiles/minecraft/$name"
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        val response = try {
            connection.connectTimeout = 5000
            connection.readTimeout = 5000
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }

        val json = JSONObject(response)
        val uuidWithoutDashes = json.getString("id")
        val formatted = uuidWithoutDashes.replace(Regex("(\\w{8})(\\w{4})(\\w{4})(\\w{4})(\\w{12})"), "$1-$2-$3-$4-$5")

        return formatted
    }

    fun fabric(): String {
        val fabricVersionsList = getXMLVersionList("https://maven.fabricmc.net/net/fabricmc/fabric-loader/maven-metadata.xml")
        return fabricVersionsList.reversed()[1]
    }

    fun forge(): String {
        val mc = mod.mc
        val jsonObject = JSONObject(fetch("https://files.minecraftforge.net/net/minecraftforge/forge/maven-metadata.json"))
        val array = jsonObject.getJSONArray(mc)

        return "$mc-${array.get(array.length() - 1).toString().split(mc)[1].substring(1)}"
    }

    fun neoForge(): String {
        val prefix = neoForgeVersionPrefix(mod.mc)
        val versions = getXMLVersionList("https://maven.neoforged.net/releases/net/neoforged/neoforge/maven-metadata.xml")
        return versions.findLast { it.startsWith(prefix) } ?: "neoForge"
    }

    fun getXMLVersionList(url: String): List<String> {
        val xmlString = fetch(url)
        val factory = DocumentBuilderFactory.newInstance()
        val builder = factory.newDocumentBuilder()
        val document = builder.parse(xmlString.byteInputStream())
        document.documentElement.normalize()
        val nodeList = document.getElementsByTagName("versions")
        val node = nodeList.item(0)
        var versions = listOf<String>()
        if (node.nodeType == Node.ELEMENT_NODE) {
            val element = node as Element
            versions = element.textContent.replace(" ", "").split("\n")
        }
        return versions
    }

    fun addToConfig(innerKey: String, value: String) = cache.put(ml.depLoader, innerKey, value)

    fun getConfigValue(outerKey: String, innerKey: String): String? = cache.get(outerKey, innerKey)

    fun removeKeysFromConfig(keys: List<String>) = cache.remove(keys)

    fun listKeys(): List<String> = cache.listKeys()

    fun clearCache() = cache.clear()

    fun createDepFile() = cache.initialize(isUpdateEnabled)
}
