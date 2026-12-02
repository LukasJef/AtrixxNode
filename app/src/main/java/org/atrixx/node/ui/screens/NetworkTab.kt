package org.atrixx.node.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.atrixx.node.AppGraph
import org.atrixx.node.server.ServerProfile
import org.atrixx.node.server.TunnelMode
import org.atrixx.node.ui.ConsoleBg
import org.atrixx.node.ui.ConsoleText
import org.atrixx.node.ui.copyToClipboard
import java.net.Inet4Address
import java.net.NetworkInterface

private fun lanAddresses(): List<String> = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .map { it.hostAddress ?: "" }
        .filter { it.isNotBlank() }
}.getOrDefault(emptyList())

@Composable
fun NetworkTab(graph: AppGraph, profile: ServerProfile, onPlayit: () -> Unit) {
    val ctx = LocalContext.current
    val addresses by graph.tunnels.addresses.collectAsState()
    val secret by graph.settings.playitSecret.collectAsState()
    var frp by remember(profile.id) { mutableStateOf(profile.frp) }
    val lan = remember { lanAddresses() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        addresses[profile.id]?.let { addr ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Public address", style = MaterialTheme.typography.labelMedium)
                        Text(addr, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    IconButton(onClick = { ctx.copyToClipboard("Server address", addr) }) { Icon(Icons.Default.ContentCopy, "Copy") }
                }
            }
        }
        Text("Same Wi-Fi: " + (lan.joinToString { "$it:${profile.port}" }.ifBlank { "not connected" }),
            style = MaterialTheme.typography.bodySmall)

        WebConsoleCard(graph)

        Text("How players reach this server", style = MaterialTheme.typography.titleMedium)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            TunnelMode.entries.forEachIndexed { i, m ->
                SegmentedButton(profile.tunnel == m, { graph.repo.update(profile.id) { it.copy(tunnel = m) } },
                    SegmentedButtonDefaults.itemShape(i, TunnelMode.entries.size)) {
                    Text(when (m) { TunnelMode.NONE -> "LAN / ports"; TunnelMode.PLAYIT -> "playit.gg"; TunnelMode.FRP -> "Own frp" })
                }
            }
        }

        when (profile.tunnel) {
            TunnelMode.NONE -> Text(
                "No tunnel. Friends on the same Wi-Fi can join directly. For internet play forward TCP port ${profile.port} " +
                    "on your router to this phone's LAN address (works only with a public IPv4, not behind CGNAT/mobile data). " +
                    "With your own domain add an A record to your public IP, or an SRV record _minecraft._tcp → your host, port ${profile.port}.",
                style = MaterialTheme.typography.bodyMedium,
            )
            TunnelMode.PLAYIT -> {
                Text("Free tunnel through your own playit.gg account – no port forwarding, no time limit. " +
                    "The tunnel is created automatically on first start.", style = MaterialTheme.typography.bodyMedium)
                if (secret == null) Button(onClick = onPlayit) { Text("Link playit account") }
                else Text("playit account linked ✓", color = MaterialTheme.colorScheme.primary)
                val log by graph.tunnels.playitAgent.log.lines.collectAsState()
                if (log.isNotEmpty()) LogBox(log)
            }
            TunnelMode.FRP -> {
                Text("Use your own VPS running frps. Players connect to the VPS (or your domain pointing to it).",
                    style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(frp.serverAddr, { frp = frp.copy(serverAddr = it.trim()) }, label = { Text("frps address (IP or domain)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(frp.serverPort.toString(), { v -> frp = frp.copy(serverPort = v.filter(Char::isDigit).take(5).toIntOrNull() ?: 0) },
                        label = { Text("frps port") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
                    OutlinedTextField(frp.remotePort.toString(), { v -> frp = frp.copy(remotePort = v.filter(Char::isDigit).take(5).toIntOrNull() ?: 0) },
                        label = { Text("Public port") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
                }
                OutlinedTextField(frp.token, { frp = frp.copy(token = it) }, label = { Text("Token") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(frp.publicHost, { frp = frp.copy(publicHost = it.trim()) }, label = { Text("Public hostname (optional, e.g. mc.example.org)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Button(onClick = { graph.repo.update(profile.id) { it.copy(frp = frp) } }, enabled = frp != profile.frp) { Text("Save") }
                Text("VPS side: run frps with bindPort = ${frp.serverPort} and the same auth.token, and open port ${frp.remotePort}/tcp in the firewall.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val log by graph.tunnels.frpProcess(profile.id).log.lines.collectAsState()
                if (log.isNotEmpty()) LogBox(log)
            }
        }
    }
}

@Composable
fun LogBox(lines: List<String>) {
    Text(
        lines.takeLast(40).joinToString("\n"),
        Modifier.fillMaxWidth().heightIn(min = 60.dp).background(ConsoleBg).padding(8.dp),
        color = ConsoleText, fontFamily = FontFamily.Monospace, fontSize = 10.sp, lineHeight = 13.sp,
    )
}

