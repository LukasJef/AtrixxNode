package org.atrixx.node.server

import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

enum class Dimension(val label: String) { OVERWORLD("Overworld"), NETHER("Nether"), END("The End") }

/**
 * World files of one server. Handles both layouts: vanilla/Forge/Fabric keep the Nether and End inside the
 * world folder (DIM-1, DIM1, or dimensions/minecraft/…), Bukkit-based servers use world_nether / world_the_end.
 */
class WorldManager(private val serverDir: File, private val backupRoot: File) {
    val levelName: String get() = ServerProperties.of(serverDir)["level-name"]?.trim()?.ifBlank { null } ?: "world"
    private val level get() = File(serverDir, levelName)

    /** Folders holding [d]'s terrain; only existing ones. */
    fun folders(d: Dimension): List<File> = when (d) {
        Dimension.OVERWORLD -> listOf("region", "entities", "poi", "dimensions/minecraft/overworld").map { File(level, it) }
        Dimension.NETHER -> listOf(File(level, "DIM-1"), File(serverDir, "${levelName}_nether"), File(level, "dimensions/minecraft/the_nether"))
        Dimension.END -> listOf(File(level, "DIM1"), File(serverDir, "${levelName}_the_end"), File(level, "dimensions/minecraft/the_end"))
    }.filter { it.exists() }

    fun exists(d: Dimension) = folders(d).isNotEmpty()

    fun sizeMb(d: Dimension): Long = folders(d).sumOf { f -> f.walkTopDown().filter { it.isFile }.sumOf { it.length() } } / 1_048_576

    /** Deletes one dimension's terrain; players and everything else stay. The server regenerates it. */
    fun reset(d: Dimension) {
        folders(d).forEach { it.deleteRecursively() }
        if (d == Dimension.END) {
            // Forget that the dragon was killed, otherwise the new End has no dragon fight.
            File(level, "data/minecraft/ender_dragon_fight.dat").delete()
        }
    }

    /** Deletes the whole world (all dimensions, player data, advancements). Optionally sets a new seed. */
    fun resetAll(newSeed: String?) {
        level.deleteRecursively()
        File(serverDir, "${levelName}_nether").deleteRecursively()
        File(serverDir, "${levelName}_the_end").deleteRecursively()
        if (newSeed != null) ServerProperties.of(serverDir).apply { this["level-seed"] = newSeed; save() }
    }

    // ---- Backups ----

    private val serverBackups get() = File(backupRoot, serverDir.name).apply { mkdirs() }

    fun backups(): List<File> = serverBackups.listFiles { f -> f.name.endsWith(".zip") }?.sortedByDescending { it.lastModified() }.orEmpty()

    private fun worldRoots(): List<File> = listOf(level, File(serverDir, "${levelName}_nether"), File(serverDir, "${levelName}_the_end"))
        .filter { it.exists() }

    fun backup(): File {
        val roots = worldRoots()
        if (roots.isEmpty()) throw IOException("There is no world yet. Start the server once.")
        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
        val out = File(serverBackups, "$levelName-$stamp.zip")
        val tmp = File(out.path + ".part")
        ZipOutputStream(tmp.outputStream().buffered()).use { zip ->
            roots.forEach { root ->
                root.walkTopDown().filter { it.isFile && it.name != "session.lock" }.forEach { f ->
                    zip.putNextEntry(ZipEntry(f.relativeTo(serverDir).invariantSeparatorsPath))
                    f.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        }
        tmp.renameTo(out)
        return out
    }

    /**
     * Imports a world someone made elsewhere (singleplayer save, another server). [zip] may contain the world
     * folder at any depth; it is found by its level.dat. Bukkit-style _nether/_the_end siblings come along.
     * Replaces the current world; the server must be stopped.
     */
    fun importWorld(zip: File) {
        val names = java.util.zip.ZipFile(zip).use { z -> z.entries().toList().map { it.name.replace('\\', '/') } }
        val levelDat = names.filter { it.endsWith("level.dat") && !it.contains("__MACOSX") }.minByOrNull { it.count { c -> c == '/' } }
            ?: throw IOException("No level.dat in this zip – it doesn't look like a Minecraft world")
        val prefix = levelDat.removeSuffix("level.dat")           // e.g. "My World/" or ""
        val parent = prefix.trimEnd('/').substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
        val base = prefix.trimEnd('/').substringAfterLast('/')
        // source prefix -> destination folder name
        val map = linkedMapOf(prefix to levelName)
        if (base.isNotEmpty()) {
            listOf("_nether", "_the_end").forEach { suf ->
                val p = "$parent$base$suf/"
                if (names.any { it.startsWith(p) }) map[p] = "$levelName$suf"
            }
        }
        worldRoots().forEach { it.deleteRecursively() }
        val root = serverDir.canonicalFile
        ZipInputStream(zip.inputStream().buffered()).use { z ->
            generateSequence { z.nextEntry }.forEach { e ->
                val name = e.name.replace('\\', '/')
                val (src, destDir) = map.entries.firstOrNull { name.startsWith(it.key) }?.toPair() ?: return@forEach
                val rel = name.removePrefix(src)
                if (rel.isEmpty() || rel.endsWith("session.lock")) return@forEach
                val dest = File(root, "$destDir/$rel").canonicalFile
                if (!dest.path.startsWith(root.path + File.separator)) throw IOException("Unsafe path in zip: ${e.name}")
                if (e.isDirectory) dest.mkdirs() else {
                    dest.parentFile?.mkdirs()
                    dest.outputStream().use { z.copyTo(it) }
                }
            }
        }
        if (!File(level, "level.dat").exists()) throw IOException("Import failed: level.dat is missing after extracting")
    }

    /** Replaces the current world with [zip]. The server must be stopped. */
    fun restore(zip: File) {
        worldRoots().forEach { it.deleteRecursively() }
        val root = serverDir.canonicalFile
        ZipInputStream(zip.inputStream().buffered()).use { z ->
            generateSequence { z.nextEntry }.forEach { e ->
                val dest = File(root, e.name).canonicalFile
                if (!dest.path.startsWith(root.path + File.separator)) throw IOException("Unsafe path in backup: ${e.name}")
                if (e.isDirectory) dest.mkdirs() else {
                    dest.parentFile?.mkdirs()
                    dest.outputStream().use { z.copyTo(it) }
                }
            }
        }
    }
}
