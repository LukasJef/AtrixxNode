package org.atrixx.node.server

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.atrixx.node.runtime.JavaRuntime
import java.io.File
import java.io.Writer
import java.util.concurrent.TimeUnit

enum class ServerState { STOPPED, INSTALLING, STARTING, RUNNING, STOPPING, CRASHED }

/** Ring buffer of console lines exposed as a StateFlow for the UI. */
class ConsoleBuffer(private val max: Int = 1500) {
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()
    fun add(line: String) = _lines.update { (it + line).takeLast(max) }
    fun clear() { _lines.value = emptyList() }
}

/** One running (or runnable) Minecraft server process. */
class ServerInstance(val id: String, private val scope: CoroutineScope) {
    val console = ConsoleBuffer()
    private val _state = MutableStateFlow(ServerState.STOPPED)
    val state: StateFlow<ServerState> = _state.asStateFlow()
    private val _players = MutableStateFlow<Set<String>>(emptySet())
    val players: StateFlow<Set<String>> = _players.asStateFlow()
    private val _progress = MutableStateFlow<Float?>(null)
    /** Install/download progress 0..1, or null when idle/indeterminate. */
    val progress: StateFlow<Float?> = _progress.asStateFlow()

    @Volatile private var process: Process? = null
    @Volatile private var stdin: Writer? = null
    @Volatile private var stopRequested = false
    private var readerJob: Job? = null

    var onStateChange: ((ServerState) -> Unit)? = null

    fun setState(s: ServerState) {
        _state.value = s
        onStateChange?.invoke(s)
    }

    fun setProgress(p: Float?) { _progress.value = p }

    fun log(line: String) = console.add(line)

    val isAlive: Boolean get() = process?.isAlive == true

    /** Runs a helper java process (e.g. Forge installer) to completion, streaming its output to the console. */
    suspend fun runJavaBlocking(rt: JavaRuntime, dir: File, tmp: File, args: List<String>): Int = withContext(Dispatchers.IO) {
        val cmd = listOf(rt.java.path, "-Djava.io.tmpdir=${tmp.path}", "-Duser.home=${dir.path}", "-XX:-UsePerfData") + args
        val pb = ProcessBuilder(cmd).directory(dir).redirectErrorStream(true)
        pb.environment().putAll(rt.env(tmp))
        val p = pb.start()
        p.inputStream.bufferedReader().useLines { seq -> seq.forEach { console.add(it) } }
        p.waitFor()
    }

    fun start(profile: ServerProfile, rt: JavaRuntime, dir: File, tmp: File) {
        if (isAlive) return
        val launch = profile.launch ?: error("Server is not installed")
        stopRequested = false
        _players.value = emptySet()

        val cmd = buildList {
            add(rt.java.path)
            add("-Xms${minOf(512, profile.ramMb)}M")
            add("-Xmx${profile.ramMb}M")
            add("-XX:+UseG1GC")
            add("-XX:-UsePerfData")
            add("-Djava.io.tmpdir=${tmp.path}")
            add("-Duser.home=${dir.path}")
            add("-Dfile.encoding=UTF-8")
            add("-Dterminal.jline=false")
            add("-Dterminal.ansi=false")
            addAll(profile.extraJvmArgs.split(' ').filter { it.isNotBlank() })
            if (launch.jar != null) {
                add("-jar"); add(launch.jar)
            } else {
                launch.argFiles.forEach { add("@$it") }
            }
            add("nogui")
        }
        console.add("[AtrixxNode] Starting ${profile.loader.display} ${profile.mcVersion} on Java ${rt.major} with ${profile.ramMb} MB RAM")
        setState(ServerState.STARTING)
        val pb = ProcessBuilder(cmd).directory(dir).redirectErrorStream(true)
        pb.environment().putAll(rt.env(tmp))
        pb.environment()["HOME"] = dir.path
        val p = try {
            pb.start()
        } catch (e: Exception) {
            console.add("[AtrixxNode] Failed to start Java: ${e.message}")
            setState(ServerState.CRASHED)
            return
        }
        process = p
        stdin = p.outputStream.bufferedWriter()
        readerJob = scope.launch(Dispatchers.IO) {
            p.inputStream.bufferedReader().useLines { seq ->
                seq.forEach { line ->
                    console.add(line)
                    parseLine(line)
                }
            }
            val code = p.waitFor()
            console.add("[AtrixxNode] Server exited with code $code")
            process = null
            stdin = null
            _players.value = emptySet()
            setState(if (stopRequested || code == 0) ServerState.STOPPED else ServerState.CRASHED)
        }
    }

    private val doneRegex = Regex("""Done \([\d.,]+s\)!""")
    private val joinRegex = Regex("""]: (\w{2,16}) joined the game""")
    private val leaveRegex = Regex("""]: (\w{2,16}) left the game""")

    private fun parseLine(line: String) {
        when {
            _state.value == ServerState.STARTING && doneRegex.containsMatchIn(line) -> setState(ServerState.RUNNING)
            else -> {
                joinRegex.find(line)?.let { m -> _players.update { it + m.groupValues[1] } }
                leaveRegex.find(line)?.let { m -> _players.update { it - m.groupValues[1] } }
            }
        }
    }

    fun sendCommand(command: String) {
        val w = stdin ?: return
        scope.launch(Dispatchers.IO) {
            runCatching {
                w.write(command.trim()); w.write("\n"); w.flush()
            }
        }
        console.add("> $command")
    }

    /** Graceful stop: `stop`, wait up to 60 s, then kill. */
    suspend fun stop() {
        val p = process ?: return
        stopRequested = true
        setState(ServerState.STOPPING)
        sendCommand("stop")
        val exited = withTimeoutOrNull(60_000) {
            while (p.isAlive) delay(250)
            true
        }
        if (exited == null) {
            console.add("[AtrixxNode] Server did not stop in time, killing it")
            p.destroy()
            if (!p.waitFor(5, TimeUnit.SECONDS)) p.destroyForcibly()
        }
        readerJob?.join()
    }

    fun kill() {
        stopRequested = true
        process?.destroyForcibly()
    }
}
