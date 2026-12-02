package org.atrixx.node.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.atrixx.node.AppGraph
import org.atrixx.node.tunnel.PlayitApi
import org.atrixx.node.tunnel.PlayitException
import org.atrixx.node.tunnel.PlayitTunnel
import org.atrixx.node.ui.BackTopBar
import org.atrixx.node.ui.copyToClipboard

@Composable
fun PlayitScreen(graph: AppGraph, onBack: () -> Unit) {
    val secret by graph.settings.playitSecret.collectAsState()
    Scaffold(topBar = { BackTopBar("playit.gg tunnels", onBack) }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (secret == null) LinkSection(graph) else LinkedSection(graph)
        }
    }
}

@Composable
private fun LinkSection(graph: AppGraph) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    var code by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var manual by remember { mutableStateOf("") }

    Text("Link your own playit.gg account", style = MaterialTheme.typography.titleLarge)
    Text("AtrixxNode runs the open-source playit agent on this phone. Your server gets a public address " +
        "without port forwarding and keeps running as long as the phone is on – no 2-hour limit, no ads.\n\n" +
        "Tap Link, sign in to playit.gg in the browser (or create a free account) and approve the agent.",
        style = MaterialTheme.typography.bodyMedium)

    Button(enabled = job?.isActive != true, modifier = Modifier.fillMaxWidth(), onClick = {
        val c = PlayitApi.newClaimCode()
        code = c
        val url = PlayitApi.claimUrl(c)
        job = scope.launch {
            val api = PlayitApi()
            status = "Waiting for approval in the browser…"
            var opened = false
            val deadline = System.currentTimeMillis() + 15 * 60_000
            while (System.currentTimeMillis() < deadline) {
                val r = runCatching { api.claimSetup(c) }
                r.onFailure { status = "playit: ${it.message} – retrying" }
                when (r.getOrNull()) {
                    "WaitingForUserVisit", "WaitingForUser" -> if (!opened) {
                        opened = true
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    }
                    "UserAccepted" -> break
                    "UserRejected" -> { status = "Rejected in the browser."; return@launch }
                }
                delay(2000)
            }
            status = "Approved, finishing setup…"
            while (System.currentTimeMillis() < deadline) {
                try {
                    val key = api.claimExchange(c)
                    graph.settings.setPlayitSecret(key)
                    status = null
                    return@launch
                } catch (e: PlayitException) {
                    status = "Waiting for playit (${e.reason})…"
                } catch (e: Exception) {
                    status = "Error: ${e.message}"
                }
                delay(2000)
            }
            status = "Timed out. Try again."
        }
    }) { Text("Link playit account") }

    if (job?.isActive == true) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        code?.let { c ->
            TextButton(onClick = { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PlayitApi.claimUrl(c)))) }) {
                Text("Open ${PlayitApi.claimUrl(c)} again")
            }
        }
        TextButton(onClick = { job?.cancel() }) { Text("Cancel") }
    }
    status?.let { Text(it) }

    Text("Advanced: already have an agent secret key?", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 16.dp))
    OutlinedTextField(manual, { manual = it.trim() }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text("Secret key") }, visualTransformation = PasswordVisualTransformation())
    OutlinedButton(enabled = manual.length > 20, onClick = {
        scope.launch {
            runCatching { PlayitApi(manual).agentId() }
                .onSuccess { graph.settings.setPlayitSecret(manual); graph.settings.playitAgentId = it }
                .onFailure { status = "Key rejected: ${it.message}" }
        }
    }) { Text("Use this key") }
}

@Composable
private fun LinkedSection(graph: AppGraph) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tunnels by remember { mutableStateOf<List<PlayitTunnel>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmUnlink by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<PlayitTunnel?>(null) }
    val running by graph.tunnels.playitAgent.running.collectAsState()
    val log by graph.tunnels.playitAgent.log.lines.collectAsState()

    fun reload() = scope.launch {
        error = null
        runCatching { graph.tunnels.api().tunnels() }.onSuccess { tunnels = it }.onFailure { error = it.message }
    }
    LaunchedEffect(Unit) { reload() }

    Text("playit account linked ✓", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
    Text(if (running) "Agent is running" else "Agent starts automatically with a server that uses playit.",
        style = MaterialTheme.typography.bodyMedium)

    Text("Tunnels of this agent", style = MaterialTheme.typography.titleMedium)
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    when (val t = tunnels) {
        null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        else -> if (t.isEmpty()) Text("None yet – one is created when you start a server with playit selected.")
        else t.forEach { tun ->
            ListItem(
                headlineContent = { Text(tun.name.ifBlank { tun.tunnelType ?: "tunnel" }) },
                supportingContent = {
                    Text(listOfNotNull(tun.address.ifBlank { null }, tun.localPort?.let { "→ 127.0.0.1:$it" }, tun.status).joinToString("  "))
                },
                trailingContent = {
                    Column {
                        if (tun.address.isNotBlank()) IconButton(onClick = { ctx.copyToClipboard("Address", tun.address) }) { Icon(Icons.Default.ContentCopy, "Copy") }
                        IconButton(onClick = { deleting = tun }) { Icon(Icons.Default.Delete, "Delete") }
                    }
                },
            )
        }
    }
    OutlinedButton(onClick = { reload() }) { Text("Refresh") }
    OutlinedButton(onClick = { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://playit.gg/account/tunnels"))) }) {
        Text("Open playit.gg dashboard (custom domains, regions)")
    }
    if (log.isNotEmpty()) { Text("Agent log", style = MaterialTheme.typography.titleSmall); LogBox(log) }
    TextButton(onClick = { confirmUnlink = true }) { Text("Unlink account", color = MaterialTheme.colorScheme.error) }

    if (confirmUnlink) AlertDialog(
        onDismissRequest = { confirmUnlink = false },
        title = { Text("Unlink playit?") },
        text = { Text("This removes the agent key from this phone. Your tunnels stay in your playit account; you can delete them on playit.gg.") },
        confirmButton = { TextButton(onClick = { graph.tunnels.playitAgent.stop(); graph.settings.setPlayitSecret(null); confirmUnlink = false }) { Text("Unlink") } },
        dismissButton = { TextButton(onClick = { confirmUnlink = false }) { Text("Cancel") } },
    )
    deleting?.let { tun ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete tunnel?") },
            text = { Text("${tun.name} (${tun.address.ifBlank { "no address" }}) will be deleted from your playit account. Its address is released and can't be recovered.") },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    scope.launch {
                        runCatching { graph.tunnels.api().deleteTunnel(tun.id) }.onFailure { error = it.message }
                        reload()
                    }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}
