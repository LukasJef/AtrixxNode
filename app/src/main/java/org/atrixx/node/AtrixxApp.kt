package org.atrixx.node

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.atrixx.node.core.AppSettings
import org.atrixx.node.core.Paths
import org.atrixx.node.runtime.RuntimeManager
import org.atrixx.node.server.ServerManager
import org.atrixx.node.server.ServerRepository
import org.atrixx.node.tunnel.TunnelManager
import org.atrixx.node.web.WebConsole

/** Manual dependency graph – small enough that a DI framework would only add weight. */
class AppGraph(app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val paths = Paths(app)
    val settings = AppSettings(app)
    val runtimes = RuntimeManager(paths)
    val repo = ServerRepository(paths)
    val tunnels = TunnelManager(paths, settings, runtimes, scope)
    val servers = ServerManager(app, paths, repo, runtimes, tunnels, scope)
    val web = WebConsole(app, settings, servers, tunnels)
}

class AtrixxApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        graph.web.apply()
    }
}
