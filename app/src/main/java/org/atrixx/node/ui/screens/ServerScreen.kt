package org.atrixx.node.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.atrixx.node.AppGraph
import org.atrixx.node.server.ContentKind
import org.atrixx.node.server.ServerProperties
import org.atrixx.node.server.ServerState
import org.atrixx.node.ui.BackTopBar
import org.atrixx.node.ui.ConsoleBg
import org.atrixx.node.ui.ConsoleText
import org.atrixx.node.ui.StatusPill
import androidx.compose.ui.platform.LocalContext

@Composable
fun ServerScreen(graph: AppGraph, id: String, onBack: () -> Unit, onPlayit: () -> Unit) {
    val servers by graph.repo.servers.collectAsState()
    val profile = servers.firstOrNull { it.id == id } ?: run { onBack(); return }
    val inst = remember(id) { graph.servers.instance(id) }
    val state by inst.state.collectAsState()
    val progress by inst.progress.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    val tabs = buildList {
        add("Console")
        if (profile.loader.content != ContentKind.NONE) add(if (profile.loader.content == ContentKind.PLUGINS) "Plugins" else "Mods")
        add("Network"); add("Settings")
    }

    Scaffold(topBar = {
        BackTopBar(profile.name, onBack) {
            StatusPill(state)
            val active = state == ServerState.RUNNING || state == ServerState.STARTING
            IconButton(
                enabled = state != ServerState.INSTALLING && state != ServerState.STOPPING,
                onClick = { if (active) graph.servers.stop(id) else graph.servers.start(id) },
            ) { Icon(if (active) Icons.Default.Stop else Icons.Default.PlayArrow, if (active) "Stop" else "Start") }
        }
    }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).imePadding()) {
            if (state == ServerState.INSTALLING || state == ServerState.STARTING) {
                val p = progress
                if (p != null) LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            ScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
                tabs.forEachIndexed { i, t -> Tab(tab == i, { tab = i }, text = { Text(t) }) }
            }
            when (tabs.getOrNull(tab)) {
                "Console" -> ConsoleTab(graph, id)
                "Mods", "Plugins" -> ContentTab(graph, profile)
                "Network" -> NetworkTab(graph, profile, onPlayit)
                "Settings" -> SettingsTab(graph, profile, onDeleted = onBack)
            }
        }
    }
}

@Composable
private fun ConsoleTab(graph: AppGraph, id: String) {
    val inst = remember(id) { graph.servers.instance(id) }
    val lines by inst.console.lines.collectAsState()
    val state by inst.state.collectAsState()
    val players by inst.players.collectAsState()
    val list = rememberLazyListState()
    var cmd by remember { mutableStateOf("") }
    val history = remember { mutableStateListOf<String>() }
    LaunchedEffect(lines.size) { if (lines.isNotEmpty()) list.scrollToItem(lines.size - 1) }

    Column(Modifier.fillMaxSize()) {
        if (state == ServerState.RUNNING) Text(
            if (players.isEmpty()) "No players online" else "Online: ${players.joinToString()}",
            Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = MaterialTheme.typography.bodySmall,
        )
        SelectionContainer(Modifier.weight(1f).fillMaxWidth().background(ConsoleBg)) {
            LazyColumn(state = list, modifier = Modifier.fillMaxSize().padding(8.dp)) {
                itemsIndexed(lines) { _, l ->
                    Text(l, color = ConsoleText, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp)
                }
            }
        }
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val send = {
                if (cmd.isNotBlank()) { inst.sendCommand(cmd.removePrefix("/")); history.add(cmd); cmd = "" }
            }
            OutlinedTextField(
                cmd, { cmd = it }, Modifier.weight(1f), singleLine = true, enabled = state == ServerState.RUNNING || state == ServerState.STARTING,
                placeholder = { Text("Command (e.g. op Steve)") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
            )
            IconButton(onClick = send) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
        }
    }
}

@Composable
private fun SettingsTab(graph: AppGraph, profile: org.atrixx.node.server.ServerProfile, onDeleted: () -> Unit) {
    val ctx = LocalContext.current
    val dir = remember(profile.id) { graph.repo.dir(profile.id) }
    val props = remember(profile.id) { ServerProperties.of(dir) }
    val maxRam = remember { maxRamMb(ctx) }
    var ram by remember(profile.id) { mutableIntStateOf(profile.ramMb) }
    var port by remember(profile.id) { mutableStateOf(profile.port.toString()) }
    var jvm by remember(profile.id) { mutableStateOf(profile.extraJvmArgs) }
    var autoRestart by remember(profile.id) { mutableStateOf(profile.autoRestart) }
    val edits = remember(profile.id) { mutableStateListOf(*props.entries().toTypedArray()) }
    var confirmDelete by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("${profile.loader.display} ${profile.mcVersion}" + (profile.loaderVersion?.let { " ($it)" } ?: "") + " · Java ${profile.javaMajor}",
            style = MaterialTheme.typography.bodyMedium)
        Text("RAM: $ram MB", style = MaterialTheme.typography.labelLarge)
        androidx.compose.material3.Slider(ram.toFloat(), { ram = ((it / 256).toInt() * 256).coerceAtLeast(512) }, valueRange = 512f..maxRam.toFloat())
        OutlinedTextField(port, { port = it.filter(Char::isDigit).take(5) }, label = { Text("Port") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(jvm, { jvm = it }, label = { Text("Extra JVM arguments") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Restart automatically after a crash", Modifier.weight(1f)); Switch(autoRestart, { autoRestart = it })
        }

        Text("server.properties", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
        if (edits.isEmpty()) Text("Start the server once to generate server.properties.", style = MaterialTheme.typography.bodySmall)
        edits.forEachIndexed { i, (k, v) ->
            if (k == "server-port") return@forEachIndexed
            OutlinedTextField(v, { edits[i] = k to it }, label = { Text(k) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        }

        Button(modifier = Modifier.fillMaxWidth(), onClick = {
            graph.repo.update(profile.id) {
                it.copy(ramMb = ram, port = port.toIntOrNull()?.coerceIn(1024, 65535) ?: it.port, extraJvmArgs = jvm.trim(), autoRestart = autoRestart)
            }
            edits.forEach { (k, v) -> props[k] = v }
            props.save()
            saved = true
        }) { Text(if (saved) "Saved – restart server to apply" else "Save") }

        Spacer(Modifier.padding(8.dp))
        OutlinedButton(onClick = { graph.servers.install(profile.id) }, modifier = Modifier.fillMaxWidth()) { Text("Reinstall / repair server files") }
        Button(onClick = { confirmDelete = true }, modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("Delete server") }
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete ${profile.name}?") },
        text = { Text("The world, mods and all files of this server will be permanently deleted. This cannot be undone.") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; graph.servers.delete(profile.id); onDeleted() }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
}
