package org.atrixx.node.server

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.atrixx.node.content.ModpackImporter
import org.atrixx.node.content.ModpackPlan
import org.atrixx.node.core.Paths
import org.atrixx.node.install.InstallContext
import org.atrixx.node.install.Mojang
import org.atrixx.node.install.Providers
import org.atrixx.node.runtime.JavaRuntime
import org.atrixx.node.runtime.RuntimeManager
import org.atrixx.node.service.ServerService
import org.atrixx.node.tunnel.TunnelManager
import java.io.File

/** Owns all server instances and ties together install, runtime, process and tunnels. */
class ServerManager(
    private val context: Context,
    private val paths: Paths,
    val repo: ServerRepository,
    val runtimes: RuntimeManager,
    val tunnels: TunnelManager,
    private val scope: CoroutineScope,
) {
    private val instances = mutableMapOf<String, ServerInstance>()
    private val _runningIds = MutableStateFlow<Set<String>>(emptySet())
    /** Servers whose process (or installer) is currently active – drives the foreground service. */
    val runningIds: StateFlow<Set<String>> = _runningIds.asStateFlow()

    @Synchronized
    fun instance(id: String): ServerInstance = instances.getOrPut(id) {
        ServerInstance(id, scope).also { inst ->
            inst.onStateChange = { s -> onState(id, s) }
        }
    }

    private fun onState(id: String, s: ServerState) {
        val active = s in setOf(ServerState.INSTALLING, ServerState.STARTING, ServerState.RUNNING, ServerState.STOPPING)
        _runningIds.value = if (active) _runningIds.value + id else _runningIds.value - id
        if (active) ServerService.ensureRunning(context) else ServerService.refresh(context)
        val profile = repo.get(id) ?: return
        when (s) {
            ServerState.STOPPED, ServerState.CRASHED -> {
                tunnels.stop(profile)
                if (s == ServerState.CRASHED && profile.autoRestart) scope.launch {
                    instance(id).log("[AtrixxNode] Crash detected, restarting in 10 s (auto-restart is on)")
                    delay(10_000)
                    start(id)
                }
            }
            else -> Unit
        }
    }

    private suspend fun runtimeFor(profile: ServerProfile, inst: ServerInstance): JavaRuntime =
        runtimes.ensureJava(profile.javaMajor, inst::log) { d, t -> inst.setProgress(if (t > 0) d.toFloat() / t else null) }
            .also { inst.setProgress(null) }

    /** Creates a profile and installs it in the background. */
    fun create(draft: ServerProfile, modpack: ModpackPlan? = null): ServerProfile {
        repo.save(draft)
        install(draft.id, modpack)
        return draft
    }

    fun install(id: String, modpack: ModpackPlan? = null) = scope.launch(Dispatchers.IO) {
        val inst = instance(id)
        var profile = repo.get(id) ?: return@launch
        val dir = repo.dir(id).apply { mkdirs() }
        inst.setState(ServerState.INSTALLING)
        try {
            val required = Mojang.javaMajor(profile.mcVersion)
            val major = runtimes.pickMajor(required)
            if (required < 17) inst.log("[AtrixxNode] Minecraft ${profile.mcVersion} wants Java $required; using Java $major (best effort).")
            profile = repo.update(id) { it.copy(javaMajor = major) }!!
            val rt = runtimeFor(profile, inst)
            val ctx = InstallContext(
                dir = dir,
                log = inst::log,
                progress = { d, t -> inst.setProgress(if (t > 0) d.toFloat() / t else null) },
                runJava = { args -> inst.runJavaBlocking(rt, dir, paths.tmp, args) },
            )
            val launch = Providers.of(profile.loader).install(ctx, profile.mcVersion, profile.loaderVersion)
            inst.setProgress(null)
            if (modpack != null) {
                inst.log("[AtrixxNode] Installing modpack files…")
                ModpackImporter.apply(modpack, dir, inst::log) { inst.setProgress(it) }
                inst.setProgress(null)
            }
            File(dir, "eula.txt").writeText("# Accepted in AtrixxNode by the user (https://aka.ms/MinecraftEULA)\neula=true\n")
            ServerProperties.of(dir).apply {
                this["server-port"] = profile.port.toString()
                if (this["motd"] == null) this["motd"] = "${profile.name} \\u00a77- hosted on AtrixxNode"
                if (this["view-distance"] == null) this["view-distance"] = "8"
                if (this["simulation-distance"] == null) this["simulation-distance"] = "6"
                save()
            }
            repo.update(id) { it.copy(launch = launch) }
            inst.log("[AtrixxNode] Installed. Press Start.")
            inst.setState(ServerState.STOPPED)
        } catch (e: Exception) {
            inst.setProgress(null)
            inst.log("[AtrixxNode] Install failed: ${e.message}")
            inst.setState(ServerState.CRASHED)
        }
    }

    fun start(id: String) = scope.launch(Dispatchers.IO) {
        val inst = instance(id)
        if (inst.isAlive) return@launch
        var profile = repo.get(id) ?: return@launch
        if (!profile.installed) { install(id); return@launch }
        try {
            val dir = repo.dir(id)
            ServerProperties.of(dir).apply { this["server-port"] = profile.port.toString(); save() }
            inst.setState(ServerState.STARTING)
            val rt = runtimeFor(profile, inst)
            inst.start(profile, rt, dir, paths.tmp)
            if (!inst.isAlive) return@launch
            // Tunnels are best effort: if they fail the server still runs on LAN.
            try {
                tunnels.start(profile, inst::log)
                if (profile.tunnel == TunnelMode.PLAYIT) scope.launch {
                    tunnels.setupPlayitTunnel(profile, inst::log) { tid ->
                        if (tid != repo.get(id)?.playitTunnelId) repo.update(id) { it.copy(playitTunnelId = tid) }
                    }
                }
            } catch (e: Exception) {
                inst.log("[AtrixxNode] Tunnel not started: ${e.message}")
            }
        } catch (e: Exception) {
            inst.log("[AtrixxNode] Start failed: ${e.message}")
            if (inst.isAlive) inst.stop()
            inst.setState(ServerState.CRASHED)
        }
    }

    fun stop(id: String) = scope.launch { instance(id).stop() }

    fun restart(id: String) = scope.launch {
        val inst = instance(id)
        inst.log("[AtrixxNode] Restarting…")
        if (inst.isAlive) inst.stop()
        start(id).join()
    }

    fun world(id: String) = WorldManager(repo.dir(id), paths.backups)

    /** Backup that also works while the server runs: flush the world to disk first. */
    suspend fun backup(id: String): File {
        val inst = instance(id)
        if (inst.isAlive) {
            inst.sendCommand("save-off", echo = false)
            inst.query("save-all flush", 30_000) { it.contains("Saved the game") || it.contains("saved", true) }
        }
        return try {
            kotlinx.coroutines.withContext(Dispatchers.IO) { world(id).backup() }
        } finally {
            if (inst.isAlive) inst.sendCommand("save-on", echo = false)
        }
    }

    fun stopAll() = scope.launch { _runningIds.value.forEach { instance(it).stop() } }

    fun delete(id: String) = scope.launch {
        val inst = instance(id)
        if (inst.isAlive) inst.stop()
        repo.get(id)?.let { p ->
            tunnels.stop(p)
            if (p.playitTunnelId != null) runCatching { tunnels.api().deleteTunnel(p.playitTunnelId) }
        }
        repo.delete(id)
        synchronized(this@ServerManager) { instances.remove(id) }
    }
}
