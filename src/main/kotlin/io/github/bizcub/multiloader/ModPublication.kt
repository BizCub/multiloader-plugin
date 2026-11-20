package io.github.bizcub.multiloader

import me.modmuss50.mpp.ModPublishExtension
import org.gradle.jvm.tasks.Jar
import org.gradle.kotlin.dsl.*
import java.io.File

internal fun MultiLoader.addPublishDep(required: Boolean, slug: String) {
    val root = project.rootProject
    @Suppress("UNCHECKED_CAST")
    val seen = root.extra.properties["multiloader.publishDeps"] as? MutableSet<String>
        ?: mutableSetOf<String>().also { root.extra["multiloader.publishDeps"] = it }
    val requirement = if (required) "requires" else "optional"
    if (!seen.add("$requirement:$slug:$slug")) return

    publishMods {
        modrinth {
            if (required) requires(slug) else optional(slug)
        }
        curseforge {
            if (required) requires(slug) else optional(slug)
        }
    }
}

internal fun MultiLoader.registerPublishConflictCheck(updateDependencies: UpdateDependencies) {
    project.gradle.taskGraph.whenReady {
        if (project.rootProject.extra.has("multiloader.publishCheckDone")) return@whenReady

        val hasPublishTask = allTasks.any { task ->
            task.name == "publishMods" ||
                    task.name.startsWith("publishModrinth") ||
                    task.name.startsWith("publishCurseforge") ||
                    task.name.startsWith("publishGithub")
        }
        if (!hasPublishTask) return@whenReady

        project.rootProject.extra["multiloader.publishCheckDone"] = true
        checkPublishConflict(updateDependencies)
    }
}

private fun MultiLoader.checkPublishConflict(updateDependencies: UpdateDependencies) {
    val id = mod.modrinth
    if (id.isBlank()) return

    val token = try {
        File("C:\\Tokens\\modrinth.txt").readText().trim()
    } catch (e: Exception) {
        ""
    }

    val latest = updateDependencies.getModrinthLatestVersion(id, token) ?: return
    val (latestVersion, latestChangelog) = latest

    val newVersion = project.version.toString()
    val newChangelog = processChangelog().trim()

    val versionConflict = latestVersion.trim() == newVersion
    val changelogConflict = latestChangelog.trim().isNotEmpty() && latestChangelog.trim() == newChangelog
    if (!versionConflict && !changelogConflict) return

    val problems = mutableListOf<String>()
    if (versionConflict) problems.add("version '$latestVersion'")
    if (changelogConflict) problems.add("changelog")

    project.logger.lifecycle(
        "[Multiloader] WARNING: Modrinth already has the latest release with the same ${problems.joinToString(" and ")}."
    )

    val forced = (project.findProperty("multiloader.forcePublish") as String?)?.lowercase()
    if (forced != null) {
        if (forced == "true" || forced == "y" || forced == "yes") {
            project.logger.lifecycle("[Multiloader] forcePublish=true -> continuing despite duplicate.")
            return
        }
        throw org.gradle.api.GradleException(
            "[Multiloader] Publication aborted (forcePublish=$forced): duplicate version/changelog already exists on Modrinth."
        )
    }

    project.logger.lifecycle("[Multiloader] Continue publishing anyway? Type 'y' to force, anything else to abort:")
    val answer = (System.console()?.readLine() ?: readlnOrNull()).orEmpty().trim().lowercase()
    if (answer != "y" && answer != "yes") {
        throw org.gradle.api.GradleException(
            "[Multiloader] Publication aborted by user: duplicate version/changelog already exists on Modrinth."
        )
    }

    project.logger.lifecycle("[Multiloader] Forcing publication despite duplicate.")
}

internal fun MultiLoader.configureModPublication() {
    mod.pubStart = mod.mc
    mod.pubEnd = if (prop("multiloader.lockPublishVersion") == "true") mod.mc else "latest"

    project.extensions.configure<ModPublishExtension>("publishMods") {
        fun tokenProvider(token: String) = project.provider {
            File("C:\\Tokens\\$token.txt").readText()
        }
        file.set(project.tasks.named<Jar>("buildMerged").flatMap { it.archiveFile })
        displayName.set("${mod.name} ${mod.version}v ${mod.mc}")
        changelog.set(project.provider { processChangelog() })
        version.set(project.version.toString())
        val releaseType = when {
            mod.version.contains("-beta.") -> BETA
            mod.version.contains("-alpha.") -> ALPHA
            else -> STABLE
        }
        type.set(releaseType)
        loaderProjects.filter { it != "common" }.forEach { modLoaders.add(it) }
        if ("fabric" in loaderProjects) modLoaders.add("quilt")

        modrinth {
            projectId.set(mod.modrinth)
            accessToken.set(tokenProvider("modrinth"))
            minecraftVersionRange {
                start.set(mod.pubStart)
                end.set(mod.pubEnd)
            }
        }
        curseforge {
            projectId.set(mod.curseforge)
            accessToken.set(tokenProvider("curseforge"))
            minecraftVersionRange {
                start.set(mod.pubStart)
                end.set(mod.pubEnd)
            }
        }
        github {
            accessToken.set(tokenProvider("github"))
            repository.set("BizCub/${mod.github}")
            commitish.set("master")
            tagName.set("v${project.version}")
        }
    }
}


private fun MultiLoader.processChangelog(): String {
    val text = rootDir.resolve("CHANGELOG.md").readText()

    val lines = text.trimEnd().lines()

    val lastLine = lines.last().trim()

    val idRegex = Regex("^[A-Za-z0-9_-]{11}$")
    if (!idRegex.matches(lastLine)) return text

    val videoBlock = """  
    **▼ Click below to watch the video review on YouTube ▼**  
  
    [![preview](https://img.youtube.com/vi/$lastLine/maxresdefault.jpg)](https://www.youtube.com/watch?v=$lastLine)  
    """.trimIndent()

    val withoutId = lines.dropLast(1).joinToString("\n").trimEnd()
    return if (withoutId.isEmpty()) videoBlock else "$withoutId\n\n$videoBlock"
}
