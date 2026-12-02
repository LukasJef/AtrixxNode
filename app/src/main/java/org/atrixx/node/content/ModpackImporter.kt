package org.atrixx.node.content

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.atrixx.node.core.Archives
import org.atrixx.node.core.Http
import org.atrixx.node.server.Loader
import java.io.File
import java.io.IOException

/** What a modpack needs: which loader/version to install before its files are copied in. */
data class ModpackPlan(
    val name: String,
    val loader: Loader,
    val mcVersion: String,
    val loaderVersion: String?,
    val extractedDir: File,
    val format: Format,
) {
    enum class Format { MRPACK, CURSEFORGE }
}

/** Imports Modrinth (.mrpack) and CurseForge (zip with manifest.json) modpacks as server installs. */
object ModpackImporter {

    fun inspect(archive: File, workDir: File): ModpackPlan {
        val dir = File(workDir, "pack-" + System.currentTimeMillis()).apply { mkdirs() }
        archive.inputStream().use { Archives.extractZipStream(it, dir) }
        val mr = File(dir, "modrinth.index.json")
        val cf = File(dir, "manifest.json")
        return when {
            mr.exists() -> {
                val idx = Http.json.parseToJsonElement(mr.readText()).jsonObject
                val deps = idx["dependencies"]!!.jsonObject
                fun d(k: String) = deps[k]?.jsonPrimitive?.contentOrNull
                val (loader, lv) = when {
                    d("neoforge") != null -> Loader.NEOFORGE to d("neoforge")
                    d("forge") != null -> Loader.FORGE to d("forge")
                    d("fabric-loader") != null -> Loader.FABRIC to d("fabric-loader")
                    d("quilt-loader") != null -> Loader.QUILT to d("quilt-loader")
                    else -> Loader.VANILLA to null
                }
                ModpackPlan(idx["name"]?.jsonPrimitive?.contentOrNull ?: archive.nameWithoutExtension,
                    loader, d("minecraft") ?: throw IOException("Pack has no minecraft version"), lv, dir, ModpackPlan.Format.MRPACK)
            }
            cf.exists() -> {
                val m = Http.json.parseToJsonElement(cf.readText()).jsonObject
                val mcObj = m["minecraft"]!!.jsonObject
                val loaders = mcObj["modLoaders"]?.jsonArray?.map { it.jsonObject }.orEmpty()
                val primary = (loaders.firstOrNull { it["primary"]?.jsonPrimitive?.booleanOrNull == true } ?: loaders.firstOrNull())
                    ?.get("id")?.jsonPrimitive?.content ?: ""
                val (loader, lv) = when {
                    primary.startsWith("neoforge-") -> Loader.NEOFORGE to primary.removePrefix("neoforge-")
                    primary.startsWith("forge-") -> Loader.FORGE to primary.removePrefix("forge-")
                    primary.startsWith("fabric-") -> Loader.FABRIC to primary.removePrefix("fabric-")
                    primary.startsWith("quilt-") -> Loader.QUILT to primary.removePrefix("quilt-")
                    primary.isBlank() -> Loader.VANILLA to null
                    else -> throw IOException("Unsupported loader in pack: $primary")
                }
                ModpackPlan(m["name"]?.jsonPrimitive?.contentOrNull ?: archive.nameWithoutExtension,
                    loader, mcObj["version"]!!.jsonPrimitive.content, lv, dir, ModpackPlan.Format.CURSEFORGE)
            }
            else -> throw IOException("Not a Modrinth or CurseForge modpack (no modrinth.index.json / manifest.json)")
        }
    }

    /** Downloads the pack's mods and copies overrides into [serverDir]. Call after the loader is installed. */
    suspend fun apply(plan: ModpackPlan, serverDir: File, log: (String) -> Unit, progress: (Float) -> Unit) {
        val root = serverDir.canonicalFile
        fun safe(rel: String): File {
            val f = File(root, rel).canonicalFile
            if (!f.path.startsWith(root.path + File.separator)) throw IOException("Blocked unsafe path in pack: $rel")
            return f
        }
        when (plan.format) {
            ModpackPlan.Format.MRPACK -> {
                val idx = Http.json.parseToJsonElement(File(plan.extractedDir, "modrinth.index.json").readText()).jsonObject
                val files = idx["files"]!!.jsonArray.map { it.jsonObject }
                    .filter { (it["env"] as? JsonObject)?.get("server")?.jsonPrimitive?.contentOrNull != "unsupported" }
                files.forEachIndexed { i, f ->
                    val path = f["path"]!!.jsonPrimitive.content
                    val url = f["downloads"]!!.jsonArray.first().jsonPrimitive.content
                    val sha1 = f["hashes"]?.jsonObject?.get("sha1")?.jsonPrimitive?.contentOrNull
                    log("[${i + 1}/${files.size}] $path")
                    Http.download(url, safe(path), sha1, "SHA-1")
                    progress((i + 1f) / files.size)
                }
                copyOverrides(File(plan.extractedDir, "overrides"), root)
                copyOverrides(File(plan.extractedDir, "server-overrides"), root)
                removeClientOnly(File(root, "mods"), log)
            }
            ModpackPlan.Format.CURSEFORGE -> {
                val m = Http.json.parseToJsonElement(File(plan.extractedDir, "manifest.json").readText()).jsonObject
                val ids = m["files"]!!.jsonArray.map { it.jsonObject }
                    .filter { it["required"]?.jsonPrimitive?.booleanOrNull != false }
                    .map { it["fileID"]!!.jsonPrimitive.long }
                if (!CurseForge.available) throw IOException("This build has no CurseForge API key")
                val files = ids.chunked(50).flatMap { CurseForge.filesById(it) }
                val mods = File(root, "mods").apply { mkdirs() }
                val blocked = mutableListOf<String>()
                files.forEachIndexed { i, f ->
                    log("[${i + 1}/${files.size}] ${f.fileName}")
                    if (f.url == null) blocked += f.fileName
                    else Http.download(f.url, File(mods, f.fileName), f.hash, f.hashAlgo)
                    progress((i + 1f) / files.size)
                }
                val overrides = m["overrides"]?.jsonPrimitive?.contentOrNull ?: "overrides"
                copyOverrides(File(plan.extractedDir, overrides), root)
                removeClientOnly(mods, log)
                if (blocked.isNotEmpty()) log("These files must be downloaded manually (author disabled 3rd-party downloads): ${blocked.joinToString()}")
            }
        }
        plan.extractedDir.deleteRecursively()
    }

    /**
     * CurseForge packs (and overrides of any pack) don't say which mods are client-only, and those crash a
     * server on start. Look every jar up on Modrinth and move the client-only ones to mods-disabled/.
     */
    private suspend fun removeClientOnly(mods: File, log: (String) -> Unit) {
        val jars = mods.listFiles { f -> f.isFile && f.name.endsWith(".jar") }?.toList().orEmpty()
        if (jars.isEmpty()) return
        log("Checking ${jars.size} mods for client-only ones…")
        val byHash = jars.associateBy { Http.hashFile(it, "SHA-1") }
        val clientOnly = runCatching { Modrinth.clientOnly(byHash.keys) }
            .onFailure { log("Couldn't check for client-only mods (${it.message}). If the server crashes, remove shader/minimap/HUD mods.") }
            .getOrDefault(emptySet())
        if (clientOnly.isEmpty()) return
        val disabled = File(mods.parentFile, "mods-disabled").apply { mkdirs() }
        clientOnly.mapNotNull { byHash[it] }.forEach { it.renameTo(File(disabled, it.name)) }
        log("Moved ${clientOnly.size} client-only mods to mods-disabled/: ${clientOnly.mapNotNull { byHash[it]?.name }.joinToString()}")
    }

    private fun copyOverrides(src: File, dest: File) {
        if (src.isDirectory) src.copyRecursively(dest, overwrite = true)
    }
}
