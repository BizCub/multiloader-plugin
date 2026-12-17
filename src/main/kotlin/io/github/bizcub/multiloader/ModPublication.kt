package io.github.bizcub.multiloader

import me.modmuss50.mpp.ModPublishExtension
import org.gradle.jvm.tasks.Jar
import org.gradle.kotlin.dsl.*
import java.io.File

internal fun MultiLoader.addPublishDep(required: Boolean, slug: String) {
    val requirement = if (required) "requires" else "optional"
    if (!rootLoader.publishDeps.add("$requirement:$slug")) return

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
        if (publishCheckDone) return@whenReady

        val hasPublishTask = allTasks.any { task ->
            task.name == "publishMods" ||
                    task.name.startsWith("publishModrinth") ||
                    task.name.startsWith("publishCurseforge") ||
                    task.name.startsWith("publishGithub")
        }
        if (!hasPublishTask) return@whenReady

        publishCheckDone = true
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
    val newChangelog = rootDir.resolve("CHANGELOG.md").readText().trim()

    val versionConflict = latestVersion.trim() == newVersion
    val previousChangelog = latestChangelog.trim()
    val changelogConflict = previousChangelog.isNotEmpty() && previousChangelog == newChangelog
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
    project.extensions.configure<ModPublishExtension>("publishMods") {
        fun tokenProvider(token: String) = project.provider {
            File("C:\\Tokens\\$token.txt").readText()
        }
        file.set(project.tasks.named<Jar>("buildMerged").flatMap { it.archiveFile })
        displayName.set("${mod.name} ${mod.version}v ${mod.mc}")
        changelog.set(project.provider { rootDir.resolve("CHANGELOG.md").readText() })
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
                start.set(mod.mc)
                end.set("latest")
            }
        }
        curseforge {
            projectId.set(mod.curseforge)
            accessToken.set(tokenProvider("curseforge"))
            minecraftVersionRange {
                start.set(mod.mc)
                end.set("latest")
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
