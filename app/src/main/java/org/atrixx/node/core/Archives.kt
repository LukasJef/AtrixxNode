package org.atrixx.node.core

import android.system.Os
import org.apache.commons.compress.archivers.ArchiveEntry
import org.apache.commons.compress.archivers.ArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Extracts .tar.xz / .tar.gz / .zip archives, keeping exec bits and symlinks (needed for the JRE). */
object Archives {

    fun extract(archive: File, destDir: File, stripComponents: Int = 0) {
        val name = archive.name.lowercase()
        archive.inputStream().buffered().use { raw ->
            when {
                name.endsWith(".tar.xz") || name.endsWith(".txz") ->
                    TarArchiveInputStream(XZCompressorInputStream(raw)).use { extractStream(it, destDir, stripComponents) }
                name.endsWith(".tar.gz") || name.endsWith(".tgz") ->
                    TarArchiveInputStream(GzipCompressorInputStream(raw)).use { extractStream(it, destDir, stripComponents) }
                name.endsWith(".zip") || name.endsWith(".mrpack") || name.endsWith(".jar") ->
                    ZipArchiveInputStream(raw).use { extractStream(it, destDir, stripComponents) }
                else -> throw IOException("Unsupported archive: ${archive.name}")
            }
        }
    }

    fun extractZipStream(input: InputStream, destDir: File) {
        ZipArchiveInputStream(BufferedInputStream(input)).use { extractStream(it, destDir, 0) }
    }

    private fun <E : ArchiveEntry> extractStream(input: ArchiveInputStream<E>, destDir: File, strip: Int) {
        destDir.mkdirs()
        val root = destDir.canonicalFile
        val symlinks = mutableListOf<Pair<File, String>>()
        while (true) {
            val entry = input.nextEntry ?: break
            val parts = entry.name.split('/').filter { it.isNotEmpty() && it != "." }
            if (parts.size <= strip) continue
            val rel = parts.drop(strip).joinToString("/")
            val out = File(root, rel).canonicalFile
            // Zip-slip protection
            if (!out.path.startsWith(root.path + File.separator) && out != root) {
                throw IOException("Blocked path traversal entry: ${entry.name}")
            }
            when {
                entry.isDirectory -> out.mkdirs()
                entry is TarArchiveEntry && entry.isSymbolicLink -> {
                    out.parentFile?.mkdirs()
                    symlinks += out to entry.linkName
                }
                else -> {
                    out.parentFile?.mkdirs()
                    out.outputStream().use { input.copyTo(it) }
                    if (entry is TarArchiveEntry && (entry.mode and 0b001_001_001) != 0) {
                        out.setExecutable(true, false)
                    }
                }
            }
        }
        for ((link, target) in symlinks) {
            runCatching {
                if (link.exists()) link.delete()
                Os.symlink(target, link.path)
            }
        }
    }
}
