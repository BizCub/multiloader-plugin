package io.github.bizcub.multiloader

import org.gradle.kotlin.dsl.*

private fun MultiLoader.removeDependencyKeys(cache: DependencyCache) {
    val availableEntries = cache.listKeys()
    if (availableEntries.isEmpty()) {
        project.logger.lifecycle("[Multiloader] dependencies.json is empty, nothing to remove.")
        return
    }

    project.logger.lifecycle("[Multiloader] Available keys:")
    availableEntries.forEachIndexed { index, entry ->
        project.logger.lifecycle("    ${index + 1}. $entry")
    }
    project.logger.lifecycle("[Multiloader] Enter numbers or keys to remove (comma/space separated):")

    val raw = (System.console()?.readLine() ?: readlnOrNull()).orEmpty()
    val tokens = raw.split(",", " ", "\n").map { it.trim() }.filter { it.isNotEmpty() }

    val keys = tokens.map { token ->
        val selectedNumber = token.toIntOrNull()
        if (selectedNumber != null && selectedNumber in 1..availableEntries.size) {
            availableEntries[selectedNumber - 1].substringBefore(" = ").trim()
        } else {
            token
        }
    }

    cache.remove(keys)
}


internal fun MultiLoader.registerRootTasks(cache: DependencyCache) {
    project.tasks {
        register("removeDependencyKeys") {
            group = "multiloader"
            doLast { removeDependencyKeys(cache) }
        }
        register("clearCache") {
            group = "multiloader"
            doLast { cache.clear() }
        }
    }
}
