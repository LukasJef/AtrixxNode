package org.atrixx.node.ui.screens

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import androidx.lifecycle.compose.LifecycleResumeEffect
import org.atrixx.node.AppGraph
import org.atrixx.node.server.ServerProfile
import org.atrixx.node.server.ServerState
import org.atrixx.node.ui.StatusDot
import org.atrixx.node.ui.stateLabel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(graph: AppGraph, onOpen: (String) -> Unit, onCreate: () -> Unit, onPlayit: () -> Unit, onSettings: () -> Unit) {
    val servers by graph.repo.servers.collectAsState()
    val ctx = LocalContext.current
    var batteryOk by remember { mutableStateOf(true) }
    LifecycleResumeEffect(Unit) {
        batteryOk = (ctx.getSystemService(PowerManager::class.java)).isIgnoringBatteryOptimizations(ctx.packageName)
        onPauseOrDispose { }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(org.atrixx.node.R.drawable.logo), null,
                            Modifier.size(34.dp))
                        androidx.compose.foundation.layout.Spacer(Modifier.size(10.dp))
                        Text("AtrixxNode", fontWeight = FontWeight.Bold)
                    }
                },
                actions = {
                    IconButton(onClick = onPlayit) { Icon(Icons.Default.Hub, "Tunnels") }
                    IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, "Settings") }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = onCreate, icon = { Icon(Icons.Default.Add, null) }, text = { Text("New server") })
        },
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!graph.runtimes.abiSupported) item {
                WarningCard("This device is not 64-bit ARM. AtrixxNode's Java runtime needs an arm64-v8a phone.")
            }
            if (!batteryOk) item {
                WarningCard(
                    "Battery optimisation is on. Android may kill your server when the screen is off.",
                    action = "Fix" to {
                        @SuppressLint("BatteryLife")
                        val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
                        runCatching { ctx.startActivity(i) }
                    },
                )
            }
            if (servers.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(top = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("No servers yet", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.padding(4.dp))
                    Text("Create a Paper, Fabric, Forge or NeoForge server,\nor import a modpack.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            items(servers, key = { it.id }) { s -> ServerCard(graph, s, onOpen) }
        }
    }
}

@Composable
private fun ServerCard(graph: AppGraph, s: ServerProfile, onOpen: (String) -> Unit) {
    val inst = remember(s.id) { graph.servers.instance(s.id) }
    val state by inst.state.collectAsState()
    val players by inst.players.collectAsState()
    val addresses by graph.tunnels.addresses.collectAsState()
    Card(
        Modifier.fillMaxWidth().clickable { onOpen(s.id) },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(state)
                    Spacer(Modifier.width(8.dp))
                    Text(s.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
                Text("${s.loader.display} ${s.mcVersion} · ${s.ramMb} MB",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val status = buildString {
                    append(stateLabel(state))
                    if (state == ServerState.RUNNING) append(" · ${players.size} online")
                    addresses[s.id]?.let { append(" · $it") }
                }
                Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val active = state in setOf(ServerState.RUNNING, ServerState.STARTING)
            FilledTonalIconButton(
                enabled = state != ServerState.INSTALLING && state != ServerState.STOPPING,
                onClick = { if (active) graph.servers.stop(s.id) else graph.servers.start(s.id) },
            ) { Icon(if (active) Icons.Default.Stop else Icons.Default.PlayArrow, if (active) "Stop" else "Start") }
        }
    }
}

@Composable
fun WarningCard(text: String, action: Pair<String, () -> Unit>? = null) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.BatteryAlert, null, tint = MaterialTheme.colorScheme.onErrorContainer)
            Spacer(Modifier.width(12.dp))
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
            if (action != null) TextButton(onClick = action.second) { Text(action.first) }
        }
    }
}
