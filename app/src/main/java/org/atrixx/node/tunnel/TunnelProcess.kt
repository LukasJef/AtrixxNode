package org.atrixx.node.tunnel

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.atrixx.node.server.ConsoleBuffer
import java.io.File

/**
 * Supervises a long-running helper binary (playitd / frpc): restarts it with backoff if it dies,
 * and streams its output into [log]. Unlike hosted services there is no session time limit.
 */
class TunnelProcess(
    private val name: String,
    private val scope: CoroutineScope,
    private val workDir: File,
) {
    val log = ConsoleBuffer(500)
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private var job: Job? = null
    @Volatile private var process: Process? = null

    fun start(command: List<String>, env: Map<String, String> = emptyMap()) {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) {
            var backoff = 2_000L
            while (isActive) {
                log.add("[$name] starting")
                val startedAt = System.currentTimeMillis()
                try {
                    val pb = ProcessBuilder(command).directory(workDir).redirectErrorStream(true)
                    pb.environment().putAll(env)
                    pb.environment()["HOME"] = workDir.path
                    val p = pb.start()
                    process = p
                    _running.value = true
                    p.inputStream.bufferedReader().useLines { seq -> seq.forEach { log.add(stripAnsi(it)) } }
                    val code = p.waitFor()
                    log.add("[$name] exited with code $code")
                } catch (e: Exception) {
                    log.add("[$name] failed: ${e.message}")
                } finally {
                    _running.value = false
                    process = null
                }
                if (!isActive) break
                if (System.currentTimeMillis() - startedAt > 60_000) backoff = 2_000L
                log.add("[$name] restarting in ${backoff / 1000}s")
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(60_000)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        process?.destroy()
        process = null
        _running.value = false
    }

    private val ansi = Regex("""\u001B\[[;\d]*[A-Za-z]""")
    private fun stripAnsi(s: String) = ansi.replace(s, "")
}
