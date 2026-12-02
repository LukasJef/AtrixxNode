package org.atrixx.node.web

import android.content.Context
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.atrixx.node.core.AppSettings
import org.atrixx.node.core.Http
import org.atrixx.node.server.PlayerAction
import org.atrixx.node.server.PlayerTools
import org.atrixx.node.server.PropertyCatalog
import org.atrixx.node.server.ServerManager
import org.atrixx.node.server.ServerProperties
import org.atrixx.node.server.ServerState
import org.atrixx.node.tunnel.TunnelManager
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Optional control panel for the local network: open http://<phone-ip>:<port> on a PC, enter the PIN
 * shown in the app, and run the servers from there (console, start/stop, players, settings).
 * Plain HTTP on the LAN only; the PIN keeps other people on the same Wi-Fi out.
 */
class WebConsole(
    private val context: Context,
    private val settings: AppSettings,
    private val servers: ServerManager,
    private val tunnels: TunnelManager,
) {
    private var http: Server? = null
    private val _status = MutableStateFlow<String?>(null)
    /** Null when stopped, otherwise a status / error line for the UI. */
    val status: StateFlow<String?> = _status.asStateFlow()

    private val tokens = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var failures = 0
    @Volatile private var lockedUntil = 0L

    fun urls(): List<String> = lanAddresses().map { "http://$it:${settings.webPort}" }

    @Synchronized
    fun apply() {
        if (settings.webConsole.value) start() else stop()
    }

    @Synchronized
    private fun start() {
        if (http != null) return
        try {
            http = Server(settings.webPort).also { it.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true) }
            _status.value = "Running on port ${settings.webPort}"
        } catch (e: IOException) {
            http = null
            _status.value = "Couldn't start: ${e.message}"
        }
    }

    @Synchronized
    fun stop() {
        http?.stop()
        http = null
        tokens.clear()
        _status.value = null
    }

    /** Signs out every browser, e.g. after the PIN was changed. */
    fun revokeAll() = tokens.clear()

    private inner class Server(port: Int) : NanoHTTPD(port) {
        override fun serve(session: IHTTPSession): Response = try {
            route(session)
        } catch (e: Exception) {
            json(Response.Status.INTERNAL_ERROR, buildJsonObject { put("error", e.message ?: "error") })
        }
    }

    private fun route(s: NanoHTTPD.IHTTPSession): NanoHTTPD.Response {
        val path = s.uri.trimEnd('/').ifEmpty { "/" }
        if (path == "/" || path == "/index.html") {
            val html = context.assets.open("web/index.html").use { it.readBytes().decodeToString() }
            return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, "text/html; charset=utf-8", html)
                .apply { addHeader("Cache-Control", "no-store") }
        }
        if (path == "/logo.png") {
            val png = context.assets.open("web/logo.png").use { it.readBytes() }
            return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, "image/png", png.inputStream(), png.size.toLong())
                .apply { addHeader("Cache-Control", "max-age=86400") }
        }
        if (path == "/api/login" && s.method == NanoHTTPD.Method.POST) return login(body(s))
        val token = s.headers["x-token"] ?: ""
        if (token !in tokens) return json(NanoHTTPD.Response.Status.UNAUTHORIZED, buildJsonObject { put("error", "login") })

        val parts = path.removePrefix("/api/").split('/')
        if (parts == listOf("servers")) return json(serverList())
        if (parts.size >= 3 && parts[0] == "servers") {
            val id = parts[1]
            servers.repo.get(id) ?: return json(NanoHTTPD.Response.Status.NOT_FOUND, buildJsonObject { put("error", "no such server") })
            val inst = servers.instance(id)
            val post = s.method == NanoHTTPD.Method.POST
            return when (parts[2]) {
                "console" -> {
                    val since = s.parameters["since"]?.firstOrNull()?.toLongOrNull() ?: 0
                    val (lines, next) = inst.console.since(since)
                    json(buildJsonObject {
                        put("next", next)
                        put("state", inst.state.value.name)
                        putJsonArray("lines") { lines.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
                    })
                }
                "command" -> if (post) {
                    val cmd = body(s)["command"]?.jsonPrimitive?.contentOrNull?.trim()?.removePrefix("/").orEmpty()
                    if (cmd.isNotEmpty()) inst.sendCommand(cmd)
                    ok()
                } else bad()
                "start" -> if (post) { servers.start(id); ok() } else bad()
                "stop" -> if (post) { servers.stop(id); ok() } else bad()
                "restart" -> if (post) { servers.restart(id); ok() } else bad()
                "player" -> if (post) {
                    val b = body(s)
                    val name = b["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val action = runCatching { PlayerAction.valueOf(b["action"]?.jsonPrimitive?.contentOrNull.orEmpty()) }.getOrNull()
                    if (!PlayerTools.validName(name) || action == null) bad()
                    else { action.commands(name).forEach { inst.sendCommand(it) }; ok() }
                } else bad()
                "inventory" -> {
                    val name = s.parameters["name"]?.firstOrNull().orEmpty()
                    val items = runBlocking { PlayerTools.inventory(inst, name) }
                    json(buildJsonObject {
                        put("ok", items != null)
                        putJsonArray("items") {
                            items.orEmpty().forEach { i -> addJsonObject { put("slot", i.slot); put("id", i.id); put("name", i.name); put("count", i.count) } }
                        }
                    })
                }
                "properties" -> {
                    val props = ServerProperties.of(servers.repo.dir(id))
                    if (post) {
                        body(s).forEach { (k, v) ->
                            val value = v.jsonPrimitive.contentOrNull ?: return@forEach
                            if (k in PropertyCatalog.hidden && k != "motd") return@forEach
                            if (k.matches(Regex("[a-z0-9.\\-]+"))) props[k] = if (k == "motd") PropertyCatalog.escape(value) else value
                        }
                        props.save()
                        ok()
                    } else json(buildJsonObject {
                        props.entries().filter { it.first !in PropertyCatalog.hidden || it.first == "motd" }.forEach { (k, v) ->
                            put(k, if (k == "motd") PropertyCatalog.unescape(v) else v)
                        }
                    })
                }
                else -> bad()
            }
        }
        return bad()
    }

    private fun serverList() = buildJsonArray {
        val addresses = tunnels.addresses.value
        servers.repo.servers.value.forEach { p ->
            val inst = servers.instance(p.id)
            addJsonObject {
                put("id", p.id)
                put("name", p.name)
                put("type", "${p.loader.short} ${p.mcVersion}")
                put("state", inst.state.value.name)
                put("running", inst.state.value == ServerState.RUNNING)
                put("port", p.port)
                put("address", addresses[p.id])
                putJsonArray("players") { inst.players.value.sorted().forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
                put("maxPlayers", inst.maxPlayers)
            }
        }
    }

    private fun login(b: JsonObject): NanoHTTPD.Response {
        val now = System.currentTimeMillis()
        if (now < lockedUntil) return json(NanoHTTPD.Response.Status.FORBIDDEN, buildJsonObject { put("error", "Too many wrong PINs. Wait a minute.") })
        val pin = b["pin"]?.jsonPrimitive?.contentOrNull?.trim()
        if (pin == null || pin != settings.webPin) {
            if (++failures >= 5) { failures = 0; lockedUntil = now + 60_000 }
            return json(NanoHTTPD.Response.Status.FORBIDDEN, buildJsonObject { put("error", "Wrong PIN") })
        }
        failures = 0
        val token = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        tokens += token
        return json(buildJsonObject {
            put("token", token)
            putJsonArray("actions") { PlayerAction.entries.forEach { a -> addJsonObject { put("id", a.name); put("label", a.label); put("confirm", a.needsConfirm) } } }
        })
    }

    private fun body(s: NanoHTTPD.IHTTPSession): JsonObject {
        val len = s.headers["content-length"]?.toIntOrNull() ?: 0
        if (len <= 0 || len > 256_000) return JsonObject(emptyMap())
        val buf = ByteArray(len)
        var read = 0
        while (read < len) {
            val n = s.inputStream.read(buf, read, len - read)
            if (n < 0) break
            read += n
        }
        return runCatching { Http.json.parseToJsonElement(buf.decodeToString(0, read)).jsonObject }.getOrDefault(JsonObject(emptyMap()))
    }

    private fun ok() = json(buildJsonObject { put("ok", true) })
    private fun bad() = json(NanoHTTPD.Response.Status.BAD_REQUEST, buildJsonObject { put("error", "bad request") })

    private fun json(body: Any, status: NanoHTTPD.Response.Status = NanoHTTPD.Response.Status.OK) = json(status, body)
    private fun json(status: NanoHTTPD.Response.Status, body: Any): NanoHTTPD.Response =
        NanoHTTPD.newFixedLengthResponse(status, "application/json; charset=utf-8", body.toString())
            .apply { addHeader("Cache-Control", "no-store") }

    companion object {
        fun lanAddresses(): List<String> = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .mapNotNull { it.hostAddress }
        }.getOrDefault(emptyList())
    }
}
