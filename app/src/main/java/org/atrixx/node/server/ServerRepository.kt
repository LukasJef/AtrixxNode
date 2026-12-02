package org.atrixx.node.server

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.atrixx.node.core.Http
import org.atrixx.node.core.Paths
import java.io.File
import java.util.UUID

/** Server profiles stored as servers/<id>/atrixx.json. */
class ServerRepository(private val paths: Paths) {
    private val _servers = MutableStateFlow(load())
    val servers: StateFlow<List<ServerProfile>> = _servers.asStateFlow()

    private fun load(): List<ServerProfile> = paths.servers.listFiles()
        ?.mapNotNull { dir ->
            val f = File(dir, CONFIG)
            if (!f.exists()) null else runCatching { Http.json.decodeFromString<ServerProfile>(f.readText()) }.getOrNull()
        }
        ?.sortedBy { it.createdAt } ?: emptyList()

    fun get(id: String): ServerProfile? = _servers.value.firstOrNull { it.id == id }

    fun dir(id: String): File = paths.server(id)

    fun newId(): String = UUID.randomUUID().toString().substring(0, 8)

    @Synchronized
    fun save(profile: ServerProfile) {
        val dir = dir(profile.id).apply { mkdirs() }
        val tmp = File(dir, "$CONFIG.tmp")
        tmp.writeText(Http.json.encodeToString(ServerProfile.serializer(), profile))
        tmp.renameTo(File(dir, CONFIG))
        _servers.value = (_servers.value.filter { it.id != profile.id } + profile).sortedBy { it.createdAt }
    }

    fun update(id: String, change: (ServerProfile) -> ServerProfile): ServerProfile? =
        get(id)?.let(change)?.also(::save)

    @Synchronized
    fun delete(id: String) {
        dir(id).deleteRecursively()
        _servers.value = _servers.value.filter { it.id != id }
    }

    /** First free port starting at 25565 among existing servers. */
    fun nextPort(): Int {
        val used = _servers.value.map { it.port }.toSet()
        return generateSequence(25565) { it + 1 }.first { it !in used }
    }

    companion object { const val CONFIG = "atrixx.json" }
}
