package io.github.bizcub.multiloader

import org.gradle.api.GradleException
import org.gradle.api.Project
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import javax.xml.parsers.DocumentBuilderFactory

internal class UpdateDependencies(private val project: Project, private val ml: MultiLoader) {
    private val mod = ml.mod
    val cache = DependencyCache(project) { mod.mc }
    val isUpdateEnabled = ml.prop("multiloader.enableDependenciesUpdate") == "true"

    private fun downloadDependency(key: String, message: String): String {
        println("[Multiloader] Downloading dependency '$key'$message ...")

        val version = when (key) {
            "fabric" -> fabric()
            "forge" -> forge()
            "neoforge" -> neoForge()
            else -> findModrinthDependency(key)
                ?: throw GradleException(
                    "[Multiloader] Dependency '$key' not found on Modrinth " +
                            "and no fallback property '${ml.getPropName(key)}' is defined"
                )
        }
        cache.put(ml.depLoader, cacheKey(key), version)
        return version
    }

    fun getDep(key: String): String {
        if (isUpdateEnabled) {
            return downloadDependency(key, "")
        }
        val configValue = cache.get(ml.depLoader, cacheKey(key))
        return configValue ?: downloadDependency(key, ", because it was not found in the config")
    }

    fun getOptionalDep(key: String): String? {
        val loader = ml.depLoader
        if (!isUpdateEnabled) cache.get(loader, key)?.let { return it }

        val version = findModrinthDependency(key)
        if (version == null) {
            project.logger.lifecycle(
                "[Multiloader] Skipping optional dependency '$key': no version for Minecraft ${mod.mc} on $loader."
            )
        } else {
            cache.put(ml.depLoader, key, version)
        }
        return version
    }

    private fun findModrinthDependency(key: String): String? =
        getLastModrinthVersion(key) ?: ml.getProp(key)

    private fun cacheKey(key: String): String = when (key) {
        "fabric", "forge", "neoforge" -> "loader"
        else -> key
    }

    private val urlCache get() = ml.rootLoader.urlCache

    private fun fetch(url: String): String = urlCache.getOrPut(url) { request(url) }

    private fun request(url: String, timeout: Int = 5000, token: String = ""): String {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = timeout
            connection.readTimeout = timeout
            if (token.isNotBlank()) connection.setRequestProperty("Authorization", token)
            connection.setRequestProperty("User-Agent", "BizCub/multiloader-plugin")
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun getLastModrinthVersion(id: String): String? {
        val json = JSONArray(fetch("https://api.modrinth.com/v2/project/$id/version"))

        val loader = ml.depLoader
        val minecraftVersion = mod.mc

        for (index in 0 until json.length()) {
            val version = json.getJSONObject(index)
            val matchesVersion = version.getJSONArray("game_versions").any { gameVersion ->
                gameVersion == minecraftVersion
            }
            if (matchesVersion && version.getJSONArray("loaders").any { it == loader }) {
                return version.getString("version_number")
            }
        }
        return null
    }

    fun getModrinthLatestVersion(id: String, token: String): Pair<String, String>? {
        return try {
            val url = "https://api.modrinth.com/v2/project/$id/version"
            val json = JSONArray(request(url, 10_000, token))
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
        val json = JSONObject(request(url))
        val uuidWithoutDashes = json.getString("id")
        val formatted = uuidWithoutDashes.replace(Regex("(\\w{8})(\\w{4})(\\w{4})(\\w{4})(\\w{12})"), "$1-$2-$3-$4-$5")

        return formatted
    }

    private fun fabric(): String {
        val fabricVersionsList = getXMLVersionList("https://maven.fabricmc.net/net/fabricmc/fabric-loader/maven-metadata.xml")
        return fabricVersionsList.lastOrNull() ?: throw GradleException("No Fabric Loader versions found")
    }

    private fun forge(): String {
        val mc = mod.mc
        val jsonObject = JSONObject(fetch("https://files.minecraftforge.net/net/minecraftforge/forge/maven-metadata.json"))
        val versions = jsonObject.optJSONArray(mc)
        if (versions == null || versions.isEmpty) throw GradleException("No Forge version for Minecraft $mc")
        return versions.getString(versions.length() - 1)
    }

    private fun neoForge(): String {
        val prefix = neoForgeVersionPrefix(mod.mc)
        val versions = getXMLVersionList("https://maven.neoforged.net/releases/net/neoforged/neoforge/maven-metadata.xml")
        return versions.findLast { it.startsWith(prefix) } ?: throw GradleException("No NeoForge version for Minecraft ${mod.mc}")
    }

    private fun getXMLVersionList(url: String): List<String> {
        val factory = DocumentBuilderFactory.newInstance()
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        val document = factory.newDocumentBuilder().parse(fetch(url).byteInputStream())
        val versions = document.getElementsByTagName("versions").item(0) as? org.w3c.dom.Element
            ?: throw GradleException("Missing versions in $url")
        val nodes = versions.getElementsByTagName("version")
        return List(nodes.length) { nodes.item(it).textContent.trim() }.filter { it.isNotEmpty() }
    }
}
