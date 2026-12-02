package org.atrixx.node.server

import java.io.File

/** Reads/writes server.properties keeping comments and key order intact. */
class ServerProperties(private val file: File) {
    private val lines: MutableList<String> = if (file.exists()) file.readLines().toMutableList() else mutableListOf()

    fun entries(): List<Pair<String, String>> = lines
        .filter { it.isNotBlank() && !it.trimStart().startsWith("#") && it.contains('=') }
        .map { it.substringBefore('=').trim() to it.substringAfter('=') }

    operator fun get(key: String): String? = entries().firstOrNull { it.first == key }?.second

    operator fun set(key: String, value: String) {
        val idx = lines.indexOfFirst { !it.trimStart().startsWith("#") && it.substringBefore('=').trim() == key }
        val line = "$key=$value"
        if (idx >= 0) lines[idx] = line else lines += line
    }

    fun save() {
        file.parentFile?.mkdirs()
        file.writeText(lines.joinToString("\n", postfix = "\n"))
    }

    companion object {
        fun of(serverDir: File) = ServerProperties(File(serverDir, "server.properties"))
    }
}
