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
import androidx.compose.material.icons.filled.RestartAlt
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
import org.atrixx.node.server.Loader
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
        add("Console"); add("Players")
        if (profile.loader.content == ContentKind.MODS) add("Mods")
        if (profile.takesPlugins) add("Plugins")
        add("World"); add("Network"); add("Settings")
    }

    Scaffold(topBar = {
        BackTopBar(profile.name, onBack) {
            StatusPill(state)
            val active = state == ServerState.RUNNING || state == ServerState.STARTING
            if (state == ServerState.RUNNING) IconButton(onClick = { graph.servers.restart(id) }) {
                Icon(Icons.Default.RestartAlt, "Restart")
            }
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
                "Players" -> PlayersTab(graph, profile)
                "Mods" -> ContentTab(graph, profile.copy(loader = profile.modLoader))
                "Plugins" -> ContentTab(graph, if (profile.loader == Loader.ARCLIGHT) profile.copy(loader = Loader.PAPER) else profile)
                "World" -> WorldTab(graph, profile)
                "Network" -> NetworkTab(graph, profile, onPlayit)
                "Settings" -> ServerSettingsTab(graph, profile, onDeleted = onBack)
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

