package org.atrixx.node.web

import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.Response.Status
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.atrixx.node.AppGraph
import org.atrixx.node.BuildConfig
import org.atrixx.node.content.ContentInstaller
import org.atrixx.node.content.CurseForge
import org.atrixx.node.content.ModpackImporter
import org.atrixx.node.content.Modrinth
import org.atrixx.node.content.Source
import org.atrixx.node.core.Http
import org.atrixx.node.install.Providers
import org.atrixx.node.server.ContentKind
import org.atrixx.node.server.Dimension
import org.atrixx.node.server.FrpSettings
import org.atrixx.node.server.Loader
import org.atrixx.node.server.PlayerAction
import org.atrixx.node.server.PlayerTools
import org.atrixx.node.server.PropType
import org.atrixx.node.server.PropertyCatalog
import org.atrixx.node.server.ServerIcon
import org.atrixx.node.server.ServerProfile
import org.atrixx.node.server.ServerProperties
import org.atrixx.node.server.ServerState
import org.atrixx.node.server.TunnelMode
import org.atrixx.node.ui.screens.maxRamMb
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Thrown by handlers to answer with an error status. */
private class ApiError(val status: Status, message: String) : Exception(message)

/**
 * Control panel for the local network: open http://<phone-ip>:<port> on a PC, enter the PIN shown in the app.
 *
 * Basic access: console, start/stop/restart, players. Full access (a separate switch in the app) adds files,
 * settings, worlds, backups, mods/plugins, new servers, modpack import and playit. Plain HTTP on the LAN; the PIN
 * keeps other people on the same Wi-Fi out.
 */
class WebConsole(private val graph: AppGraph, private val context: android.content.Context) {
    private val settings get() = graph.settings
    private val servers get() = graph.servers
    private val repo get() = graph.repo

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
            route(Req(session))
        } catch (e: ApiError) {
            json(e.status, buildJsonObject { put("error", e.message ?: "error") })
        } catch (e: Exception) {
            json(Status.INTERNAL_ERROR, buildJsonObject { put("error", e.message ?: e.javaClass.simpleName) })
        }.apply {
            // A POST body we didn't read (e.g. a refused upload) would corrupt the next request on a kept-alive socket.
            if (session.method == Method.POST) closeConnection(true)
        }
    }

    /** One request with small helpers. */
    private class Req(val s: NanoHTTPD.IHTTPSession) {
        val path = s.uri.trimEnd('/').ifEmpty { "/" }
        val post = s.method == NanoHTTPD.Method.POST
        fun q(name: String): String? = s.parameters[name]?.firstOrNull()
        private var cached: JsonObject? = null
        val length get() = s.headers["content-length"]?.toLongOrNull() ?: 0L

        /** JSON body (small requests). */
        fun body(): JsonObject = cached ?: run {
            val len = length.toInt()
            if (len <= 0 || len > 2_000_000) return JsonObject(emptyMap())
            val buf = ByteArray(len)
            var read = 0
            while (read < len) { val n = s.inputStream.read(buf, read, len - read); if (n < 0) break; read += n }
            runCatching { Http.json.parseToJsonElement(buf.decodeToString(0, read)).jsonObject }.getOrDefault(JsonObject(emptyMap()))
        }.also { cached = it }

        fun str(key: String): String? = body()[key]?.let { (it as? JsonPrimitive)?.contentOrNull }
        fun bool(key: String): Boolean? = body()[key]?.let { (it as? JsonPrimitive)?.booleanOrNull }
        fun int(key: String): Int? = body()[key]?.let { (it as? JsonPrimitive)?.intOrNull }

        /** Streams a raw request body (uploads of any size) into [dest]. */
        fun bodyTo(dest: File) {
            var left = length
            if (left <= 0) throw ApiError(Status.BAD_REQUEST, "Empty upload")
            dest.parentFile?.mkdirs()
            val tmp = File(dest.path + ".upload")
            tmp.outputStream().buffered().use { out ->
                val buf = ByteArray(256 * 1024)
                while (left > 0) {
                    val n = s.inputStream.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (n < 0) break
                    out.write(buf, 0, n)
                    left -= n
                }
            }
            if (left > 0) { tmp.delete(); throw ApiError(Status.BAD_REQUEST, "Upload was interrupted") }
            dest.delete()
            if (!tmp.renameTo(dest)) { tmp.copyTo(dest, overwrite = true); tmp.delete() }
        }
    }

    // ------------------------------------------------------------------ routing

    private fun route(r: Req): NanoHTTPD.Response {
        when (r.path) {
            "/", "/index.html" -> return asset("web/index.html", "text/html; charset=utf-8", cache = false)
            "/logo.png" -> return asset("web/logo.png", "image/png", cache = true)
            "/api/login" -> return login(r)
        }
        val token = r.s.headers["x-token"] ?: r.q("token") ?: ""
        if (token !in tokens) throw ApiError(Status.UNAUTHORIZED, "login")
        val full = settings.webFullAccess.value
        fun needFull() { if (!settings.webFullAccess.value) throw ApiError(Status.FORBIDDEN, "full") }

        val p = r.path.removePrefix("/api/").split('/')
        return when {
            p == listOf("session") -> json(session(full))
            p == listOf("system") -> json(system(full))
            p == listOf("servers") -> json(serverList())
            p == listOf("servers", "create") && r.post -> { needFull(); json(createServer(r)) }
            p == listOf("import") && r.post -> { needFull(); json(importModpack(r)) }
            p == listOf("loaders") -> json(buildJsonArray {
                Loader.entries.forEach { l -> addJsonObject { put("id", l.name); put("name", l.short); put("full", l.display); put("content", l.content.name) } }
            })
            p.size == 3 && p[0] == "loaders" && p[2] == "versions" -> json(versions(p[1]))
            p.size == 3 && p[0] == "loaders" && p[2] == "builds" -> json(builds(p[1], r.q("mc") ?: throw ApiError(Status.BAD_REQUEST, "mc")))
            p.firstOrNull() == "playit" -> { if (p.size > 1 || r.post) needFull(); json(playit(r, p.getOrNull(1))) }
            p.size >= 3 && p[0] == "servers" -> serverRoute(r, p[1], p.drop(2), full, ::needFull)
            else -> throw ApiError(Status.NOT_FOUND, "unknown endpoint")
        }
    }

    private fun serverRoute(r: Req, id: String, p: List<String>, full: Boolean, needFull: () -> Unit): NanoHTTPD.Response {
        val profile = repo.get(id) ?: throw ApiError(Status.NOT_FOUND, "no such server")
        val inst = servers.instance(id)
        val dir = repo.dir(id)
        fun webLog(msg: String) = inst.log("[Web] $msg")
        return when (p.first()) {
            // ---- basic ----
            "console" -> {
                val (lines, next) = inst.console.since(r.q("since")?.toLongOrNull() ?: 0)
                json(buildJsonObject {
                    put("next", next); put("state", inst.state.value.name)
                    put("progress", inst.progress.value?.let { JsonPrimitive(it) } ?: JsonNull)
                    putJsonArray("lines") { lines.forEach { add(JsonPrimitive(it)) } }
                })
            }
            "command" -> { post(r); r.str("command")?.trim()?.removePrefix("/")?.takeIf { it.isNotEmpty() }?.let { inst.sendCommand(it) }; ok() }
            "start" -> { post(r); servers.start(id); ok() }
            "stop" -> { post(r); servers.stop(id); ok() }
            "restart" -> { post(r); servers.restart(id); ok() }
            "kill" -> { post(r); inst.kill(); ok() }
            "player" -> {
                post(r)
                val name = r.str("name").orEmpty()
                val action = runCatching { PlayerAction.valueOf(r.str("action").orEmpty()) }.getOrNull()
                if (!PlayerTools.validName(name) || action == null) throw ApiError(Status.BAD_REQUEST, "bad player action")
                action.commands(name).forEach { inst.sendCommand(it) }
                ok()
            }
            "players" -> json(buildJsonObject {
                putJsonArray("online") { inst.players.value.sorted().forEach { add(JsonPrimitive(it)) } }
                put("max", inst.maxPlayers)
                listOf("ops" to "ops.json", "whitelist" to "whitelist.json", "banned" to "banned-players.json").forEach { (k, f) ->
                    putJsonArray(k) { PlayerTools.listFile(dir, f).forEach { add(JsonPrimitive(it)) } }
                }
            })
            "inventory" -> {
                val items = runBlocking { PlayerTools.inventory(inst, r.q("name").orEmpty()) }
                json(buildJsonObject {
                    put("ok", items != null)
                    putJsonArray("items") { items.orEmpty().forEach { i -> addJsonObject { put("slot", i.slot); put("id", i.id); put("name", i.name); put("count", i.count) } } }
                })
            }
            "icon" -> if (r.post) {
                needFull()
                val ok = r.s.inputStream.let { input -> ServerIcon.save(LimitedStream(input, r.length), File(dir, "server-icon.png")) }
                if (!ok) throw ApiError(Status.BAD_REQUEST, "Not an image")
                webLog("server icon changed"); ok()
            } else {
                val f = File(dir, "server-icon.png")
                if (f.exists()) NanoHTTPD.newFixedLengthResponse(Status.OK, "image/png", f.inputStream(), f.length())
                    .apply { addHeader("Cache-Control", "no-store") }
                else asset("web/logo.png", "image/png", cache = true)
            }
            "settings" -> if (r.post) { needFull(); saveSettings(r, profile, dir); webLog("settings changed"); ok() } else json(settingsJson(profile, dir))

            // ---- full access ----
            else -> {
                needFull()
                when (p.first()) {
                    "files" -> files(r, dir, p.drop(1), ::webLog)
                    "world" -> json(world(r, id, p.getOrNull(1), inst.isAlive, ::webLog))
                    "backup" -> {
                        val f = File(File(graph.paths.backups, id), r.q("name").orEmpty())
                        if (!f.isFile || f.parentFile?.name != id) throw ApiError(Status.NOT_FOUND, "no such backup")
                        download(f)
                    }
                    "content" -> json(content(r, profile, dir, p.getOrNull(1), ::webLog))
                    "network" -> { post(r); saveNetwork(r, profile); ok() }
                    "reinstall" -> { post(r); stopped(inst.isAlive); servers.install(id); ok() }
                    "delete" -> { post(r); servers.delete(id); ok() }
                    else -> throw ApiError(Status.NOT_FOUND, "unknown endpoint")
                }
            }
        }
    }

    // ------------------------------------------------------------------ session / system

    private fun session(full: Boolean) = buildJsonObject {
        put("full", full)
        put("version", BuildConfig.VERSION_NAME)
        put("curseforge", CurseForge.available)
        putJsonArray("actions") { PlayerAction.entries.forEach { a -> addJsonObject { put("id", a.name); put("label", a.label); put("confirm", a.needsConfirm) } } }
    }

    private fun system(full: Boolean) = buildJsonObject {
        put("full", full)
        put("version", BuildConfig.VERSION_NAME)
        put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
        put("android", Build.VERSION.RELEASE)
        put("maxRam", maxRamMb(context))
        put("freeStorageMb", graph.paths.root.usableSpace / 1_048_576)
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (battery != null) {
            val level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (level >= 0) put("battery", level * 100 / scale)
            put("charging", battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0)
            put("temperature", battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0)
        }
        putJsonArray("lan") { lanAddresses().forEach { add(JsonPrimitive(it)) } }
    }

    private fun serverList() = buildJsonArray {
        val addresses = graph.tunnels.addresses.value
        repo.servers.value.forEach { p ->
            val inst = servers.instance(p.id)
            addJsonObject {
                put("id", p.id)
                put("name", p.name)
                put("loader", p.loader.name)
                put("type", "${p.loader.short} ${p.mcVersion}")
                put("mc", p.mcVersion)
                put("state", inst.state.value.name)
                put("running", inst.state.value == ServerState.RUNNING)
                put("port", p.port)
                put("ram", p.ramMb)
                put("tunnel", p.tunnel.name)
                put("address", addresses[p.id])
                put("startedAt", if (inst.isAlive) inst.startedAt else 0)
                put("mods", p.loader.content == ContentKind.MODS)
                put("plugins", p.takesPlugins)
                putJsonArray("players") { inst.players.value.sorted().forEach { add(JsonPrimitive(it)) } }
                put("maxPlayers", inst.maxPlayers)
            }
        }
    }

    // ------------------------------------------------------------------ settings

    private fun settingsJson(profile: ServerProfile, dir: File) = buildJsonObject {
        val props = ServerProperties.of(dir)
        val values = props.entries().toMap()
        putJsonObject("profile") {
            put("name", profile.name); put("ramMb", profile.ramMb); put("port", profile.port)
            put("autoRestart", profile.autoRestart); put("extraJvmArgs", profile.extraJvmArgs)
            put("maxRam", maxRamMb(context)); put("type", "${profile.loader.display} ${profile.mcVersion}")
            put("loaderVersion", profile.loaderVersion?.let { Providers.of(profile.loader).label(it) })
            put("java", profile.javaMajor)
            put("tunnel", profile.tunnel.name)
            putJsonObject("frp") {
                put("serverAddr", profile.frp.serverAddr); put("serverPort", profile.frp.serverPort)
                put("remotePort", profile.frp.remotePort); put("publicHost", profile.frp.publicHost); put("hasToken", profile.frp.token.isNotEmpty())
            }
        }
        put("generated", values.isNotEmpty())
        put("motd", PropertyCatalog.unescape(values["motd"] ?: "A Minecraft Server"))
        put("hasIcon", File(dir, "server-icon.png").exists())
        putJsonArray("groups") {
            PropertyCatalog.groups.forEach { g ->
                addJsonObject {
                    put("name", g)
                    putJsonArray("props") {
                        PropertyCatalog.specs.filter { it.group == g && (values.isEmpty() || it.key in values) }.forEach { spec ->
                            addJsonObject {
                                put("key", spec.key); put("label", spec.label); put("help", spec.help)
                                put("value", values[spec.key] ?: spec.default ?: "")
                                when (val t = spec.type) {
                                    is PropType.Bool -> { put("type", "bool"); put("inverted", t.inverted) }
                                    is PropType.Number -> { put("type", "number"); put("min", t.min); put("max", t.max); put("step", t.step); put("unit", t.unit) }
                                    is PropType.Choice -> { put("type", "choice"); putJsonArray("options") { t.options.forEach { (v, l) -> addJsonArray { add(JsonPrimitive(v)); add(JsonPrimitive(l)) } } } }
                                    PropType.Text -> put("type", "text")
                                }
                            }
                        }
                    }
                }
            }
        }
        putJsonArray("other") {
            values.keys.filter { PropertyCatalog.spec(it) == null && it !in PropertyCatalog.hidden }.sorted().forEach { k ->
                addJsonObject { put("key", k); put("value", values[k]) }
            }
        }
    }

    private fun saveSettings(r: Req, profile: ServerProfile, dir: File) {
        val b = r.body()
        (b["profile"] as? JsonObject)?.let { pr ->
            fun s(k: String) = (pr[k] as? JsonPrimitive)?.contentOrNull
            repo.update(profile.id) {
                it.copy(
                    name = s("name")?.trim()?.take(40)?.ifBlank { null } ?: it.name,
                    ramMb = s("ramMb")?.toIntOrNull()?.coerceIn(512, 32768) ?: it.ramMb,
                    port = s("port")?.toIntOrNull()?.coerceIn(1024, 65535) ?: it.port,
                    autoRestart = s("autoRestart")?.toBooleanStrictOrNull() ?: it.autoRestart,
                    extraJvmArgs = s("extraJvmArgs")?.trim() ?: it.extraJvmArgs,
                )
            }
        }
        val props = ServerProperties.of(dir)
        (b["props"] as? JsonObject)?.forEach { (k, v) ->
            val value = (v as? JsonPrimitive)?.contentOrNull ?: return@forEach
            if (k in PropertyCatalog.hidden || !k.matches(Regex("[a-z0-9.\\-_]+")) || value.contains('\n')) return@forEach
            props[k] = value
        }
        r.str("motd")?.let { props["motd"] = PropertyCatalog.escape(it.lines().take(2).joinToString("\n")) }
        props.save()
    }

    private fun saveNetwork(r: Req, profile: ServerProfile) {
        val mode = runCatching { TunnelMode.valueOf(r.str("mode").orEmpty()) }.getOrElse { throw ApiError(Status.BAD_REQUEST, "mode") }
        val f = r.body()["frp"] as? JsonObject
        repo.update(profile.id) { p ->
            p.copy(tunnel = mode, frp = if (f == null) p.frp else FrpSettings(
                serverAddr = f.s("serverAddr")?.trim() ?: p.frp.serverAddr,
                serverPort = f.s("serverPort")?.toIntOrNull() ?: p.frp.serverPort,
                token = f.s("token")?.takeIf { it.isNotEmpty() } ?: p.frp.token,
                remotePort = f.s("remotePort")?.toIntOrNull() ?: p.frp.remotePort,
                publicHost = f.s("publicHost")?.trim() ?: p.frp.publicHost,
            ))
        }
    }

    // ------------------------------------------------------------------ files

    private fun resolve(dir: File, rel: String?): File {
        val root = dir.canonicalFile
        val f = File(root, rel.orEmpty().trimStart('/')).canonicalFile
        if (f != root && !f.path.startsWith(root.path + File.separator)) throw ApiError(Status.FORBIDDEN, "Path outside the server folder")
        return f
    }

    private fun files(r: Req, dir: File, p: List<String>, log: (String) -> Unit): NanoHTTPD.Response {
        val target = resolve(dir, r.q("path"))
        val rel = { f: File -> f.relativeTo(dir.canonicalFile).invariantSeparatorsPath }
        return when (p.firstOrNull()) {
            null, "list" -> {
                if (!target.isDirectory) throw ApiError(Status.NOT_FOUND, "Not a folder")
                json(buildJsonObject {
                    put("path", rel(target))
                    putJsonArray("entries") {
                        (target.listFiles() ?: emptyArray()).sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() })).forEach { f ->
                            addJsonObject {
                                put("name", f.name); put("dir", f.isDirectory)
                                put("size", if (f.isFile) f.length() else 0); put("modified", f.lastModified())
                            }
                        }
                    }
                })
            }
            "read" -> {
                if (!target.isFile) throw ApiError(Status.NOT_FOUND, "No such file")
                if (target.length() > 3_000_000) throw ApiError(Status.BAD_REQUEST, "File is too big to edit here – download it instead")
                NanoHTTPD.newFixedLengthResponse(Status.OK, "text/plain; charset=utf-8", target.readText())
            }
            "download" -> if (target.isDirectory) zipDownload(target) else if (target.isFile) download(target) else throw ApiError(Status.NOT_FOUND, "No such file")
            "write" -> { post(r); r.bodyTo(target); log("edited ${rel(target)}"); ok() }
            "upload" -> {
                post(r)
                val name = r.q("name")?.substringAfterLast('/')?.substringAfterLast('\\')?.takeIf { it.isNotBlank() && it != ".." }
                    ?: throw ApiError(Status.BAD_REQUEST, "name")
                val dest = resolve(dir, rel(target) + "/" + name)
                r.bodyTo(dest)
                if (r.q("extract") == "1" && name.endsWith(".zip", true)) {
                    extractZip(dest, target)
                    dest.delete()
                    log("uploaded and extracted $name into /${rel(target)}")
                } else log("uploaded /${rel(dest)} (${dest.length() / 1024} KB)")
                ok()
            }
            "mkdir" -> { post(r); resolve(dir, r.str("path")).mkdirs(); ok() }
            "delete" -> {
                post(r)
                val f = resolve(dir, r.str("path"))
                if (f == dir.canonicalFile) throw ApiError(Status.FORBIDDEN, "Can't delete the server folder")
                f.deleteRecursively(); log("deleted /${rel(f)}"); ok()
            }
            "rename" -> {
                post(r)
                val from = resolve(dir, r.str("from")); val to = resolve(dir, r.str("to"))
                if (to.exists()) throw ApiError(Status.CONFLICT, "${to.name} already exists")
                to.parentFile?.mkdirs()
                if (!from.renameTo(to)) throw ApiError(Status.INTERNAL_ERROR, "Rename failed")
                log("renamed /${rel(from)} → /${rel(to)}"); ok()
            }
            "unzip" -> {
                post(r)
                val f = resolve(dir, r.str("path"))
                extractZip(f, f.parentFile!!); log("extracted /${rel(f)}"); ok()
            }
            else -> throw ApiError(Status.NOT_FOUND, "unknown endpoint")
        }
    }

    private fun extractZip(zip: File, into: File) {
        val root = into.canonicalFile
        java.util.zip.ZipInputStream(zip.inputStream().buffered()).use { z ->
            generateSequence { z.nextEntry }.forEach { e ->
                val dest = File(root, e.name).canonicalFile
                if (!dest.path.startsWith(root.path + File.separator)) throw ApiError(Status.BAD_REQUEST, "Unsafe path in zip: ${e.name}")
                if (e.isDirectory) dest.mkdirs() else { dest.parentFile?.mkdirs(); dest.outputStream().use { z.copyTo(it) } }
            }
        }
    }

    // ------------------------------------------------------------------ world & backups

    private fun world(r: Req, id: String, action: String?, running: Boolean, log: (String) -> Unit): JsonObject {
        val w = servers.world(id)
        when (action) {
            null -> Unit
            "reset" -> { post(r); stopped(running); val d = Dimension.valueOf(r.str("dim").orEmpty()); w.reset(d); log("reset ${d.label}") }
            "resetAll" -> { post(r); stopped(running); w.resetAll(r.str("seed")?.trim().orEmpty()); log("deleted the whole world") }
            "backup" -> { post(r); val f = runBlocking { servers.backup(id) }; log("backup ${f.name}") }
            "restore" -> { post(r); stopped(running); w.restore(backupFile(id, r.str("name"))); log("restored backup ${r.str("name")}") }
            "deleteBackup" -> { post(r); backupFile(id, r.str("name")).delete() }
            "upload" -> {
                post(r); stopped(running)
                val zip = File(graph.paths.downloads, "world-upload-${System.currentTimeMillis()}.zip")
                try { r.bodyTo(zip); w.importWorld(zip) } finally { zip.delete() }
                log("imported an uploaded world")
            }
            else -> throw ApiError(Status.NOT_FOUND, "unknown endpoint")
        }
        return buildJsonObject {
            put("level", w.levelName)
            put("running", running)
            putJsonArray("dims") { Dimension.entries.forEach { d -> addJsonObject { put("id", d.name); put("label", d.label); put("exists", w.exists(d)); put("mb", w.sizeMb(d)) } } }
            putJsonArray("backups") { w.backups().forEach { b -> addJsonObject { put("name", b.name); put("mb", b.length() / 1_048_576.0); put("time", b.lastModified()) } } }
        }
    }

    private fun backupFile(id: String, name: String?): File {
        val f = File(File(graph.paths.backups, id), name.orEmpty())
        if (name.isNullOrBlank() || name.contains('/') || name.contains("..") || !f.isFile) throw ApiError(Status.NOT_FOUND, "no such backup")
        return f
    }

    // ------------------------------------------------------------------ mods & plugins

    private fun content(r: Req, profile: ServerProfile, dir: File, action: String?, log: (String) -> Unit): JsonObject {
        val plugins = (r.q("kind") ?: r.str("kind")) == "plugins"
        val loader = if (plugins) (if (profile.loader.content == ContentKind.PLUGINS) profile.loader else Loader.PAPER) else profile.modLoader
        val kind = if (plugins) ContentKind.PLUGINS else ContentKind.MODS
        val installer = ContentInstaller(dir, profile.copy(loader = loader))
        val folder = File(dir, loader.contentFolder)
        fun file(name: String?): File {
            val f = File(folder, name.orEmpty())
            if (name.isNullOrBlank() || name.contains('/') || name.contains("..") || !f.isFile) throw ApiError(Status.NOT_FOUND, "no such file")
            return f
        }
        return when (action) {
            null -> buildJsonObject {
                putJsonArray("installed") {
                    installer.installed().forEach { (f, meta) ->
                        addJsonObject {
                            put("file", f.name); put("enabled", !f.name.endsWith(".disabled")); put("size", f.length())
                            put("title", meta?.title?.ifBlank { null } ?: f.name.removeSuffix(".disabled").removeSuffix(".jar"))
                            put("version", meta?.versionName); put("source", meta?.source?.name)
                        }
                    }
                }
            }
            "search" -> {
                val source = if (r.q("source") == "CURSEFORGE" && CurseForge.available) Source.CURSEFORGE else Source.MODRINTH
                val q = r.q("q").orEmpty()
                val hits = runBlocking {
                    if (source == Source.MODRINTH) Modrinth.search(q, loader, profile.mcVersion, kind)
                    else CurseForge.search(q, loader, profile.mcVersion, kind)
                }
                buildJsonObject {
                    putJsonArray("hits") {
                        hits.forEach { h ->
                            addJsonObject {
                                put("source", h.source.name); put("id", h.id); put("title", h.title); put("description", h.description)
                                put("author", h.author); put("downloads", h.downloads); put("icon", h.iconUrl)
                                put("installed", installer.isInstalled(h.source, h.id))
                            }
                        }
                    }
                }
            }
            "install" -> {
                post(r)
                val source = Source.valueOf(r.str("source") ?: "MODRINTH")
                val id = r.str("id") ?: throw ApiError(Status.BAD_REQUEST, "id")
                val title = r.str("title") ?: id
                val names = runBlocking {
                    val files = if (source == Source.MODRINTH) Modrinth.versions(id, loader, profile.mcVersion) else CurseForge.files(id, loader, profile.mcVersion)
                    val f = files.firstOrNull() ?: throw ApiError(Status.NOT_FOUND, "No version of $title for ${loader.short} ${profile.mcVersion}")
                    if (f.url == null) throw ApiError(Status.BAD_REQUEST, "The author of $title doesn't allow downloads outside CurseForge")
                    installer.install(f, title) { }
                }
                log("installed ${names.joinToString()}")
                buildJsonObject { putJsonArray("installed") { names.forEach { add(JsonPrimitive(it)) } } }
            }
            "toggle" -> { post(r); val t = installer.toggle(file(r.str("file"))); log("${if (t.name.endsWith(".disabled")) "disabled" else "enabled"} ${t.name.removeSuffix(".disabled")}"); buildJsonObject { put("ok", true) } }
            "remove" -> { post(r); val f = file(r.str("file")); installer.remove(f); log("removed ${f.name}"); buildJsonObject { put("ok", true) } }
            "upload" -> {
                post(r)
                val name = r.q("name")?.substringAfterLast('/')?.takeIf { it.endsWith(".jar", true) } ?: throw ApiError(Status.BAD_REQUEST, "Only .jar files")
                r.bodyTo(File(folder, name)); log("uploaded ${loader.contentFolder}/$name")
                buildJsonObject { put("ok", true) }
            }
            else -> throw ApiError(Status.NOT_FOUND, "unknown endpoint")
        }
    }

    // ------------------------------------------------------------------ new servers

    private fun loaderOf(id: String) = runCatching { Loader.valueOf(id) }.getOrElse { throw ApiError(Status.BAD_REQUEST, "unknown loader") }

    private fun versions(loader: String) = buildJsonArray {
        runBlocking { Providers.of(loaderOf(loader)).gameVersions() }.take(300).forEach { add(JsonPrimitive(it)) }
    }

    private fun builds(loader: String, mc: String) = buildJsonArray {
        val prov = Providers.of(loaderOf(loader))
        runBlocking { prov.loaderVersions(mc) }.take(100).forEach { v -> addJsonArray { add(JsonPrimitive(v)); add(JsonPrimitive(prov.label(v))) } }
    }

    private fun createServer(r: Req): JsonObject {
        if (r.bool("eula") != true) throw ApiError(Status.BAD_REQUEST, "You have to accept the Minecraft EULA")
        val loader = loaderOf(r.str("loader").orEmpty())
        val mc = r.str("mc")?.takeIf { it.isNotBlank() } ?: throw ApiError(Status.BAD_REQUEST, "Pick a Minecraft version")
        val p = ServerProfile(
            id = repo.newId(), name = r.str("name")?.trim()?.take(40)?.ifBlank { null } ?: "My server",
            loader = loader, mcVersion = mc, loaderVersion = r.str("loaderVersion")?.ifBlank { null },
            ramMb = (r.int("ram") ?: 2048).coerceIn(512, maxRamMb(context)), port = repo.nextPort(),
        )
        settings.eulaAccepted = true
        servers.create(p)
        return buildJsonObject { put("id", p.id) }
    }

    private fun importModpack(r: Req): JsonObject {
        if (r.q("eula") != "1") throw ApiError(Status.BAD_REQUEST, "You have to accept the Minecraft EULA")
        val archive = File(graph.paths.downloads, "web-import-${System.currentTimeMillis()}.zip")
        r.bodyTo(archive)
        val plan = try { ModpackImporter.inspect(archive, graph.paths.tmp) } finally { archive.delete() }
        val p = ServerProfile(
            id = repo.newId(), name = (r.q("name")?.ifBlank { null } ?: plan.name).take(40), loader = plan.loader,
            mcVersion = plan.mcVersion, loaderVersion = plan.loaderVersion,
            ramMb = (r.q("ram")?.toIntOrNull() ?: 4096).coerceIn(512, maxRamMb(context)), port = repo.nextPort(),
        )
        settings.eulaAccepted = true
        servers.create(p, plan)
        return buildJsonObject { put("id", p.id); put("name", p.name); put("type", "${plan.loader.short} ${plan.mcVersion}") }
    }

    // ------------------------------------------------------------------ playit

    private fun playit(r: Req, action: String?): JsonObject {
        val t = graph.tunnels
        when (action) {
            null -> Unit
            "link" -> { post(r); t.startLink() }
            "cancel" -> { post(r); t.cancelLink() }
            "unlink" -> { post(r); t.playitAgent.stop(); settings.setPlayitSecret(null) }
            "start" -> { post(r); t.startAgentAfterLink { t.playitAgent.log.add(it) } }
            "deleteTunnel" -> { post(r); runBlocking { t.api().deleteTunnel(r.str("id") ?: throw ApiError(Status.BAD_REQUEST, "id")) } }
            else -> throw ApiError(Status.NOT_FOUND, "unknown endpoint")
        }
        val linked = settings.playitSecret.value != null
        return buildJsonObject {
            put("linked", linked)
            put("running", t.playitAgent.running.value)
            t.link.value?.let { l -> putJsonObject("link") { put("url", l.url); put("status", l.status); put("done", l.done); put("failed", l.failed) } }
            putJsonArray("log") { t.playitAgent.log.lines.value.takeLast(60).forEach { add(JsonPrimitive(it)) } }
            if (linked && action == null && r.q("tunnels") == "1") {
                val tunnels = runCatching { runBlocking { t.api().tunnels() } }
                tunnels.onFailure { put("error", it.message) }
                putJsonArray("tunnels") {
                    tunnels.getOrDefault(emptyList()).forEach { tun ->
                        addJsonObject { put("id", tun.id); put("name", tun.name); put("address", tun.address); put("port", tun.localPort); put("status", tun.status) }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ auth

    private fun login(r: Req): NanoHTTPD.Response {
        post(r)
        val now = System.currentTimeMillis()
        if (now < lockedUntil) throw ApiError(Status.FORBIDDEN, "Too many wrong PINs. Wait a minute.")
        val pin = r.str("pin")?.trim()
        if (pin == null || pin != settings.webPin) {
            if (++failures >= 5) { failures = 0; lockedUntil = now + 60_000 }
            throw ApiError(Status.FORBIDDEN, "Wrong PIN")
        }
        failures = 0
        val token = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        tokens += token
        return json(buildJsonObject { put("token", token) })
    }

    // ------------------------------------------------------------------ helpers

    private fun post(r: Req) { if (!r.post) throw ApiError(Status.METHOD_NOT_ALLOWED, "POST required") }
    private fun stopped(running: Boolean) { if (running) throw ApiError(Status.CONFLICT, "Stop the server first") }

    private fun asset(path: String, mime: String, cache: Boolean): NanoHTTPD.Response {
        val bytes = context.assets.open(path).use { it.readBytes() }
        return NanoHTTPD.newFixedLengthResponse(Status.OK, mime, bytes.inputStream(), bytes.size.toLong())
            .apply { addHeader("Cache-Control", if (cache) "max-age=86400" else "no-store") }
    }

    private fun download(f: File): NanoHTTPD.Response =
        NanoHTTPD.newFixedLengthResponse(Status.OK, "application/octet-stream", f.inputStream(), f.length()).apply {
            addHeader("Content-Disposition", "attachment; filename*=UTF-8''" + URLEncoder.encode(f.name, "UTF-8").replace("+", "%20"))
        }

    /** Streams a folder as a zip without building it on disk first. */
    private fun zipDownload(dir: File): NanoHTTPD.Response {
        val input = PipedInputStream(256 * 1024)
        val out = PipedOutputStream(input)
        Thread {
            runCatching {
                ZipOutputStream(out).use { zip ->
                    dir.walkTopDown().filter { it.isFile && it.name != "session.lock" }.forEach { f ->
                        zip.putNextEntry(ZipEntry(dir.name + "/" + f.relativeTo(dir).invariantSeparatorsPath))
                        f.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            }
        }.apply { isDaemon = true }.start()
        return NanoHTTPD.newChunkedResponse(Status.OK, "application/zip", input).apply {
            addHeader("Content-Disposition", "attachment; filename*=UTF-8''" + URLEncoder.encode(dir.name + ".zip", "UTF-8").replace("+", "%20"))
        }
    }

    private fun ok() = json(buildJsonObject { put("ok", true) })

    private fun json(body: JsonElement) = json(Status.OK, body)
    private fun json(status: Status, body: JsonElement): NanoHTTPD.Response =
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

private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

/** Reads at most [limit] bytes so a decoder can't run past the request body. */
private class LimitedStream(private val inner: InputStream, private var limit: Long) : InputStream() {
    override fun read(): Int = if (limit <= 0) -1 else inner.read().also { if (it >= 0) limit-- }
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (limit <= 0) return -1
        val n = inner.read(b, off, minOf(len.toLong(), limit).toInt())
        if (n > 0) limit -= n
        return n
    }
}

