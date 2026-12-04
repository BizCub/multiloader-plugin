package io.github.bizcub.multiloader

import java.io.File

internal fun MultiLoader.prepareProjectFiles() {
    setCustomProjectIcon()
    updateOrCreateIssueTemplates()
    updateOrCreateChangelogFile()
    updateOrCreateGitIgnoreFile()
    setServerProperties()
}

internal fun getResource(resource: String): String =
    MultiLoaderPlugin::class.java.classLoader.getResource(resource)!!.readText()

private fun writeIfChanged(file: File, content: String) {
    if (!file.exists() || file.readText() != content) {
        file.parentFile?.mkdirs()
        file.writeText(content)
    }
}

private fun MultiLoader.setCustomProjectIcon() {
    if (iconFile.exists()) {
        iconFile.copyTo(project.file(".idea/icon.png"), true)
    }
}

private fun MultiLoader.setServerProperties() {
    serverRunFile.mkdirs()
    writeIfChanged(serverRunFile.resolve("eula.txt"), "eula=true")
    val propertiesFile = serverRunFile.resolve("server.properties")
    if (!propertiesFile.exists()) {
        propertiesFile.writeText("online-mode=false")
    }
}

internal fun MultiLoader.createRunConfiguration() {
    val dir = rootDir.resolve(".idea/runConfigurations")
    dir.mkdirs()

    val template = getResource("runConfiguration/main.xml")
    val desired = linkedMapOf<String, String>()

    fun add(name: String, tasks: List<String>, folder: String = "") {
        val fileName = name.replace(" ", "")
        val folderAttr = if (folder.isEmpty()) "" else " folderName=\"$folder\""
        val tasksXml = tasks.joinToString("\n") { "                <option value=\"$it\"/>" }
        desired["Multiloader_$fileName.xml"] = template
            .replace("%NAME%", name)
            .replace("%TASKS%", tasksXml)
            .replace("%FOLDER%", folderAttr)
    }

    fun add(name: String, task: String, folder: String = "") {
        add(name, listOf(task), folder)
    }

    val loaders = loaderProjects.filterNot { it == "common" }
    loaders.forEach { loader ->
        val name = if (loader == "neoforge") "NeoForge" else loader.replaceFirstChar { it.uppercase() }
        add("Run $name Client", ":$loader:runClient", "Run")
        add("Run $name Server", ":$loader:runServer", "Run")
    }
    if (loaders.isNotEmpty()) {
        add("Run All Clients", loaders.map { ":$it:runClient" }, "Run")
        add("Run All Servers", loaders.map { ":$it:runServer" }, "Run")
    }

    add("Build", "buildMerged", "Build")
    getRootExtraSourceSets().forEach { ssName ->
        val capitalized = ssName.replaceFirstChar { it.uppercase() }
        add("Build $capitalized", "build$capitalized", "Build")
    }

    add("Clear Cache", "clearCache", "Cache")
    add("Remove Keys", "removeDependencyKeys", "Cache")

    add("Publish Mods", "publishMods", "Publish")
    add("Publish Modrinth", "publishModrinth", "Publish")
    add("Publish Curseforge", "publishCurseforge", "Publish")
    add("Publish Github", "publishGithub", "Publish")

    if (prop("multiloader.enableLocalMavenRunConfiguration") == "true") {
        add("Publish to Maven Local", "publishToMavenLocal", "Publish")
    }

    desired.forEach { (name, content) ->
        writeIfChanged(dir.resolve(name), content)
    }
    dir.listFiles { file ->
        file.isFile && file.name.startsWith("Multiloader_") && file.extension == "xml" && file.name !in desired
    }?.forEach(File::delete)
}

private fun MultiLoader.updateOrCreateIssueTemplates() {
    val issueTemplatesDir = rootDir.resolve(".github/ISSUE_TEMPLATE")
    issueTemplatesDir.mkdirs()
    writeIfChanged(issueTemplatesDir.resolve("bug-report.yml"), getResource("issueTemplate/bug-report.yml"))
    writeIfChanged(issueTemplatesDir.resolve("new-feature.yml"), getResource("issueTemplate/new-feature.yml"))
    writeIfChanged(issueTemplatesDir.resolve("config.yml"), getResource("issueTemplate/config.yml"))
}

private fun MultiLoader.updateOrCreateChangelogFile() {
    rootDir.resolve("CHANGELOG.md").createNewFile()
}

private fun MultiLoader.updateOrCreateGitIgnoreFile() {
    writeIfChanged(rootDir.resolve(".gitignore"), getResource("mainFiles/gitignore.txt"))
}
