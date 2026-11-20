package io.github.bizcub.multiloader

import org.gradle.kotlin.dsl.*

private fun MultiLoader.removeDependencyKeys(updateDependencies: UpdateDependencies) {
    val availableEntries = updateDependencies.listKeys()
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

    updateDependencies.removeKeysFromConfig(keys)
}


internal fun MultiLoader.registerRootTasks(updateDependencies: UpdateDependencies) {
    project.tasks {
        register("removeDependencyKeys") {
            group = "multiloader"
            doLast { removeDependencyKeys(updateDependencies) }
        }
        register("clearCache") {
            group = "multiloader"
            doLast { updateDependencies.clearCache() }
        }
    }
}
