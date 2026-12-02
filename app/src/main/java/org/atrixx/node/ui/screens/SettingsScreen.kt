package org.atrixx.node.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.atrixx.node.AppGraph
import org.atrixx.node.BuildConfig
import org.atrixx.node.ui.BackTopBar

@Composable
fun SettingsScreen(graph: AppGraph, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    val installed = remember(refresh) { graph.runtimes.installedMajors() }
    val running = graph.servers.runningIds.collectAsState().value.isNotEmpty()

    Scaffold(topBar = { BackTopBar("Settings", onBack) }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            WebConsoleCard(graph)

            Text("Java runtimes", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
            if (installed.isEmpty()) Text("None downloaded yet. The right Java is downloaded automatically when you install a server.",
                style = MaterialTheme.typography.bodySmall)
            installed.forEach { major ->
                ListItem(
                    headlineContent = { Text("Java $major") },
                    supportingContent = { Text("OpenJDK for Android (arm64)") },
                    trailingContent = {
                        IconButton(enabled = !running, onClick = { graph.runtimes.deleteJava(major); refresh++ }) { Icon(Icons.Default.Delete, "Delete") }
                    },
                )
            }

            Text("Device", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
            Text("${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} · ${Build.SUPPORTED_ABIS.firstOrNull()}\n" +
                "Suggested max server RAM: ${maxRamMb(ctx)} MB", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://dontkillmyapp.com/${Build.MANUFACTURER.lowercase()}"))) }) {
                Text("Keep servers alive on ${Build.MANUFACTURER} (dontkillmyapp.com)")
            }

            Text("About", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
            Text("AtrixxNode ${BuildConfig.VERSION_NAME} – free & open source (GPL-3.0). No ads, no tracking.\n\n" +
                "Uses: playit-agent (BSD-2-Clause), frp (Apache-2.0), OpenJDK (GPLv2 + Classpath Exception, Termux builds), " +
                "OkHttp, Apache Commons Compress, XZ for Java, Jetpack Compose (Apache-2.0).\n" +
                "Not an official Minecraft product. Not approved by or associated with Mojang or Microsoft.",
                style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/${BuildConfig.GITHUB_REPO}"))) }) {
                Text("Source code & updates on GitHub")
            }
        }
    }
}
