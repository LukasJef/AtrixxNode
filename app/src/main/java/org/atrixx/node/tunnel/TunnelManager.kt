package org.atrixx.node.tunnel

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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

    /**
     * Starts the shared playit agent. [holder] is a server id (or "setup" right after linking); the agent
     * keeps running while at least one holder needs it.
     */
    suspend fun startPlayitAgent(holder: String, log: (String) -> Unit) {
        val secret = settings.playitSecret.value ?: throw IOException("Link your playit account first (playit.gg screen)")
        val bin = runtimes.ensurePlayit(log)
        synchronized(playitUsers) { playitUsers += holder }
        playitAgent.start(listOf(bin.path, "--secret", secret.trim(), "--socket-path", File(paths.tunnels, "playit.sock").path))
    }

    fun releasePlayitAgent(holder: String) {
        val empty = synchronized(playitUsers) { playitUsers -= holder; playitUsers.isEmpty() }
        if (empty) playitAgent.stop()
    }

    private var setupHold: Job? = null

    /** Runs the agent for a few minutes after linking so playit.gg sees it come online and finishes setup. */
    fun startAgentAfterLink(log: (String) -> Unit) {
        setupHold?.cancel()
        setupHold = scope.launch {
            runCatching { startPlayitAgent(SETUP, log) }.onFailure { log("[playit] ${it.message}") }
            delay(5 * 60_000)
            releasePlayitAgent(SETUP)
        }
    }

    /**
     * After the agent was started: waits until playit knows it, makes sure a Minecraft tunnel points at
     * the server's port and publishes its address. Never throws: a tunnel problem must not stop the server.
     */
    suspend fun setupPlayitTunnel(profile: ServerProfile, log: (String) -> Unit, saveTunnelId: (String) -> Unit) {
        try {
            val api = api()
            var agentId: String? = null
            for (attempt in 1..20) {
                agentId = runCatching { api.agentId() }.onFailure {
                    if (attempt == 1 || attempt % 5 == 0) log("[playit] waiting for the agent to connect (${it.message})")
                }.getOrNull()
                if (agentId != null) break
                delay(3000)
            }
            if (agentId == null) {
                log("[playit] The agent key was rejected by playit.gg. Unlink and link your account again on the playit.gg screen.")
                return
            }
            settings.playitAgentId = agentId
            var tunnelId: String? = null
            for (attempt in 1..10) {
                try {
                    val existing = api.tunnels()
                    val mine = existing.firstOrNull { it.id == profile.playitTunnelId }
                        ?: existing.firstOrNull { it.localPort == profile.port && it.tunnelType == "minecraft-java" }
                    tunnelId = mine?.id ?: run {
                        log("[playit] creating Minecraft tunnel for port ${profile.port}")
                        api.createMinecraftTunnel(agentId, "AtrixxNode ${profile.name}".filter { it.code in 32..126 }, profile.port)
                    }
                    break
                } catch (e: PlayitException) {
                    // A brand-new agent has to report its version first (AgentVersionTooOld until then).
                    log("[playit] tunnel not ready: ${PlayitApi.explain(e.reason)}")
                    if (e.reason in PlayitApi.FATAL || e.reason.startsWith("validation")) return
                    delay(6000)
                }
            }
            val id = tunnelId ?: return
            saveTunnelId(id)
            repeat(40) {
                val t = runCatching { api.tunnels() }.getOrNull()?.firstOrNull { it.id == id }
                if (t != null && t.address.isNotBlank()) {
                    setAddress(profile.id, t.address)
                    log("[playit] public address: ${t.address}")
                    return
                }
                delay(3000)
            }
            log("[playit] the tunnel exists but has no address yet, check the playit.gg screen")
        } catch (e: Exception) {
            log("[playit] ${e.message}")
        }
    }

    suspend fun start(profile: ServerProfile, log: (String) -> Unit) {
        when (profile.tunnel) {
            TunnelMode.NONE -> Unit
            TunnelMode.PLAYIT -> startPlayitAgent(profile.id, log)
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
        releasePlayitAgent(profile.id)
        _addresses.update { it - profile.id }
    }

    private fun setAddress(id: String, addr: String) = _addresses.update { it + (id to addr) }

    /** Progress of a playit account link started from the web console. */
    data class LinkState(val url: String, val status: String, val done: Boolean = false, val failed: Boolean = false)
    private val _link = MutableStateFlow<LinkState?>(null)
    val link: StateFlow<LinkState?> = _link.asStateFlow()
    private var linkJob: Job? = null

    /** Starts the playit claim flow and returns the URL the user has to open and approve. */
    fun startLink(): String {
        linkJob?.cancel()
        val code = PlayitApi.newClaimCode()
        val url = PlayitApi.claimUrl(code)
        _link.value = LinkState(url, "Open the link, sign in to playit.gg and approve the agent")
        linkJob = scope.launch {
            val api = PlayitApi()
            val deadline = System.currentTimeMillis() + 20 * 60_000
            var accepted = false
            while (!accepted && System.currentTimeMillis() < deadline) {
                when (runCatching { api.claimSetup(code) }.getOrNull()) {
                    "WaitingForUser" -> _link.value = LinkState(url, "Approve the agent on playit.gg")
                    "UserAccepted" -> accepted = true
                    "UserRejected" -> { _link.value = LinkState(url, "Rejected on playit.gg", failed = true); return@launch }
                }
                if (!accepted) delay(1500)
            }
            while (System.currentTimeMillis() < deadline) {
                try {
                    val key = api.claimExchange(code)
                    settings.setPlayitSecret(key.trim())
                    startAgentAfterLink { playitAgent.log.add(it) }
                    _link.value = LinkState(url, "Linked", done = true)
                    return@launch
                } catch (e: PlayitException) {
                    _link.value = LinkState(url, "Finishing (${e.reason})…")
                } catch (e: Exception) {
                    _link.value = LinkState(url, "Error: ${e.message}")
                }
                delay(1500)
            }
            _link.value = LinkState(url, "Timed out", failed = true)
        }
        return url
    }

    fun cancelLink() { linkJob?.cancel(); _link.value = null }

    companion object { private const val SETUP = "setup" }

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
