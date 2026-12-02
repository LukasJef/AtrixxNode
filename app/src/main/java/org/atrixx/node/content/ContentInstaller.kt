package org.atrixx.node.content

import kotlinx.serialization.Serializable
import org.atrixx.node.core.Http
import org.atrixx.node.server.ServerProfile
import java.io.File
import java.io.IOException

@Serializable
data class InstalledContent(
    val fileName: String,
    val source: Source,
    val projectId: String,
    val fileId: String,
    val title: String = "",
    val versionName: String = "",
)

@Serializable
private data class ContentIndex(val items: List<InstalledContent> = emptyList())

/** Installs mods/plugins into a server, resolving required dependencies; keeps a small index. */
class ContentInstaller(private val serverDir: File, private val profile: ServerProfile) {
    private val folder = File(serverDir, profile.loader.contentFolder).apply { mkdirs() }
    private val indexFile = File(serverDir, "atrixx-content.json")

    private fun loadIndex(): ContentIndex =
        if (indexFile.exists()) runCatching { Http.json.decodeFromString<ContentIndex>(indexFile.readText()) }.getOrElse { ContentIndex() }
        else ContentIndex()

    private fun saveIndex(i: ContentIndex) = indexFile.writeText(Http.json.encodeToString(ContentIndex.serializer(), i))

    /** Jar files present in mods/ or plugins/, with index metadata when known. */
    fun installed(): List<Pair<File, InstalledContent?>> {
        val idx = loadIndex().items.associateBy { it.fileName }
        return (folder.listFiles() ?: emptyArray())
            .filter { it.isFile && (it.name.endsWith(".jar") || it.name.endsWith(".jar.disabled")) }
            .sortedBy { it.name.lowercase() }
            .map { it to idx[it.name.removeSuffix(".disabled")] }
    }

    fun isInstalled(source: Source, projectId: String) =
        loadIndex().items.any { it.source == source && it.projectId == projectId && File(folder, it.fileName).exists() }

    fun remove(file: File) {
        file.delete()
        saveIndex(ContentIndex(loadIndex().items.filter { it.fileName != file.name.removeSuffix(".disabled") }))
    }

    fun toggle(file: File): File {
        val target = if (file.name.endsWith(".disabled")) File(folder, file.name.removeSuffix(".disabled"))
        else File(folder, file.name + ".disabled")
        file.renameTo(target)
        return target
    }

    /**
     * Installs [file] and, recursively, its required dependencies (picking the newest compatible version).
     * Returns the list of installed file names.
     */
    suspend fun install(file: ContentFile, title: String, log: (String) -> Unit): List<String> {
        val done = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        installRec(file, title, log, done, seen, depth = 0)
        return done
    }

    private suspend fun installRec(
        file: ContentFile, title: String, log: (String) -> Unit,
        done: MutableList<String>, seen: MutableSet<String>, depth: Int,
    ) {
        if (!seen.add("${file.source}:${file.projectId}")) return
        if (depth > 0 && isInstalled(file.source, file.projectId)) return
        val url = file.url ?: throw IOException(
            "\"$title\" can't be downloaded automatically (the author disabled 3rd-party downloads on CurseForge). Download it in a browser and add it via Files."
        )
        // Remove older versions of the same project before adding the new one.
        loadIndex().items.filter { it.source == file.source && it.projectId == file.projectId }
            .forEach { File(folder, it.fileName).delete() }
        log("Downloading ${file.fileName}")
        Http.download(url, File(folder, file.fileName), file.hash, file.hashAlgo)
        val idx = loadIndex()
        saveIndex(ContentIndex(idx.items.filter { !(it.source == file.source && it.projectId == file.projectId) } +
            InstalledContent(file.fileName, file.source, file.projectId, file.fileId, title, file.versionName)))
        done += file.fileName

        if (depth > 8) return
        val loader = profile.loader
        val mc = profile.mcVersion
        for (ref in file.requiredDeps) {
            val dep: ContentFile? = runCatching {
                when (file.source) {
                    Source.MODRINTH -> ref.versionId?.let { Modrinth.version(it) }
                        ?: ref.projectId?.let { Modrinth.versions(it, loader, mc).firstOrNull() }
                    Source.CURSEFORGE -> ref.projectId?.let { CurseForge.files(it, loader, mc).firstOrNull() }
                }
            }.getOrNull()
            if (dep == null) { log("Warning: no compatible version of required dependency ${ref.projectId ?: ref.versionId}"); continue }
            installRec(dep, dep.fileName, log, done, seen, depth + 1)
        }
    }
}
