package org.atrixx.node.tunnel

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.atrixx.node.core.AppSettings
import org.atrixx.node.core.Paths
import org.atrixx.node.runtime.RuntimeManager
import org.atrixx.node.server.ServerProfile
import org.atrixx.node.server.TunnelMode
import java.io.File
import java.io.IOException

/**
 * Runs the tunnels: one shared playit agent for the whole app (one playit "agent" can carry many
 * tunnels) and one frpc per server that uses a self-hosted frp server.
 */
class TunnelManager(
    private val paths: Paths,
    private val settings: AppSettings,
    private val runtimes: RuntimeManager,
    private val scope: CoroutineScope,
) {
    val playitAgent = TunnelProcess("playit", scope, paths.tunnels)
    private val frpProcs = mutableMapOf<String, TunnelProcess>()
    private val playitUsers = mutableSetOf<String>()

    /** Public address per server id, once known. */
    private val _addresses = MutableStateFlow<Map<String, String>>(emptyMap())
    val addresses: StateFlow<Map<String, String>> = _addresses.asStateFlow()

    fun frpProcess(serverId: String) = frpProcs.getOrPut(serverId) { TunnelProcess("frp", scope, paths.tunnels) }

    fun api(): PlayitApi = PlayitApi(settings.playitSecret.value ?: throw IOException("playit account is not linked"))

    /** Makes sure a playit tunnel exists for [profile]; returns the updated tunnel id. */
    suspend fun ensurePlayitTunnel(profile: ServerProfile, log: (String) -> Unit): String {
        val api = api()
        val agentId = settings.playitAgentId ?: api.agentId().also { settings.playitAgentId = it }
        val existing = runCatching { api.tunnels() }.getOrDefault(emptyList())
        val mine = existing.firstOrNull { it.id == profile.playitTunnelId }
            ?: existing.firstOrNull { it.localPort == profile.port && it.tunnelType == "minecraft-java" }
        if (mine != null) {
            if (mine.address.isNotBlank()) setAddress(profile.id, mine.address)
            return mine.id
        }
        log("[playit] creating Minecraft tunnel for port ${profile.port}")
        return api.createMinecraftTunnel(agentId, "AtrixxNode · ${profile.name}", profile.port)
    }

    suspend fun refreshPlayitAddress(profile: ServerProfile) {
        val t = runCatching { api().tunnels() }.getOrNull()?.firstOrNull { it.id == profile.playitTunnelId } ?: return
        if (t.address.isNotBlank()) setAddress(profile.id, t.address)
    }

    suspend fun start(profile: ServerProfile, log: (String) -> Unit) {
        when (profile.tunnel) {
            TunnelMode.NONE -> Unit
            TunnelMode.PLAYIT -> {
                val secret = settings.playitSecret.value ?: throw IOException("Link your playit account first (Tunnels tab)")
                val bin = runtimes.ensurePlayit(log)
                playitUsers += profile.id
                playitAgent.start(listOf(bin.path, "--secret", secret, "--socket-path", File(paths.tunnels, "playit.sock").path))
            }
            TunnelMode.FRP -> {
                val f = profile.frp
                if (f.serverAddr.isBlank()) throw IOException("Set your frp server address first")
                val bin = runtimes.ensureFrpc(log)
                val conf = File(paths.tunnels, "frpc-${profile.id}.toml")
                conf.writeText(buildFrpConfig(profile))
                frpProcess(profile.id).start(listOf(bin.path, "-c", conf.path))
                val host = f.publicHost.ifBlank { f.serverAddr }
                setAddress(profile.id, if (f.remotePort == 25565) host else "$host:${f.remotePort}")
            }
        }
    }

    fun stop(profile: ServerProfile) {
        frpProcs[profile.id]?.stop()
        playitUsers -= profile.id
        if (playitUsers.isEmpty()) playitAgent.stop()
        _addresses.update { it - profile.id }
    }

    private fun setAddress(id: String, addr: String) = _addresses.update { it + (id to addr) }

    private fun esc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")

    fun buildFrpConfig(p: ServerProfile): String = buildString {
        val f = p.frp
        appendLine("serverAddr = \"${esc(f.serverAddr)}\"")
        appendLine("serverPort = ${f.serverPort}")
        if (f.token.isNotBlank()) {
            appendLine("auth.method = \"token\"")
            appendLine("auth.token = \"${esc(f.token)}\"")
        }
        appendLine("loginFailExit = false")
        appendLine()
        appendLine("[[proxies]]")
        appendLine("name = \"atrixx-${p.id}\"")
        appendLine("type = \"tcp\"")
        appendLine("localIP = \"127.0.0.1\"")
        appendLine("localPort = ${p.port}")
        appendLine("remotePort = ${f.remotePort}")
    }
}
