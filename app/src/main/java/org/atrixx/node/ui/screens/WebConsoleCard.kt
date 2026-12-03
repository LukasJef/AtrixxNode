package org.atrixx.node.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.atrixx.node.AppGraph
import org.atrixx.node.ui.copyToClipboard

/** Switch, PIN and address of the LAN web console. */
@Composable
fun WebConsoleCard(graph: AppGraph) {
    val ctx = LocalContext.current
    val on by graph.settings.webConsole.collectAsState()
    val full by graph.settings.webFullAccess.collectAsState()
    var askFull by remember { mutableStateOf(false) }
    val status by graph.web.status.collectAsState()
    var pin by remember { mutableStateOf(graph.settings.webPin) }
    val urls = remember(on, status) { graph.web.urls() }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SwitchRow("Web console on your network",
                "Control your servers from a PC or tablet on the same Wi-Fi: console, start/stop, players, settings.", on) {
                graph.settings.setWebConsole(it)
                graph.web.apply()
            }
            if (on) {
                status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (urls.isEmpty()) Text("Connect the phone to Wi-Fi to get an address.", style = MaterialTheme.typography.bodySmall)
                urls.forEach { url ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(url, Modifier.weight(1f), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                        IconButton(onClick = { ctx.copyToClipboard("Web console", url) }) { Icon(Icons.Default.ContentCopy, "Copy") }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("PIN: ", style = MaterialTheme.typography.bodyLarge)
                    Text(pin, fontFamily = FontFamily.Monospace, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        pin = graph.settings.newPin().also { graph.settings.webPin = it }
                        graph.web.revokeAll()
                    }) { Text("New PIN") }
                }
                SwitchRow("Full access",
                    "Also files, settings, worlds, backups, mods & plugins, new servers, modpack import and playit – everything the app can do.", full) {
                    if (it) askFull = true else graph.settings.setWebFullAccess(false)
                }
                Text("Anyone on this network with the PIN can control your servers. Don't use it on public Wi-Fi.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (askFull) AlertDialog(
        onDismissRequest = { askFull = false },
        title = { Text("Turn on full access?") },
        text = { Text("Whoever signs in with the PIN can then read, change and delete any server file, replace worlds and install mods. Only do this on your own Wi-Fi.") },
        confirmButton = { TextButton(onClick = { askFull = false; graph.settings.setWebFullAccess(true) }) { Text("Turn on") } },
        dismissButton = { TextButton(onClick = { askFull = false }) { Text("Cancel") } },
    )
}
