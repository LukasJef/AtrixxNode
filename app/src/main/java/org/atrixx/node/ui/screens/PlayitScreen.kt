package org.atrixx.node.ui.screens

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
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
import androidx.compose.material3.Surface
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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

/**
 * The playit.gg claim page inside the app. playit can't redirect back to an app, so we show the page
 * ourselves and close it as soon as the claim is approved.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun ClaimPage(url: String, status: String?, onClose: () -> Unit, onOpenBrowser: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Close") }
                    Text(status ?: "Sign in and approve AtrixxNode", Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = onOpenBrowser) { Text("Browser") }
                }
                LinearProgressIndicator(Modifier.fillMaxWidth())
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            webChromeClient = WebChromeClient()
                            webViewClient = object : WebViewClient() {
                                @Deprecated("Needed for API < 24")
                                override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
                                    val host = Uri.parse(url).host ?: return true
                                    // Stay on playit.gg; anything else (e.g. Discord links) goes to the browser.
                                    if (host == "playit.gg" || host.endsWith(".playit.gg")) return false
                                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                    return true
                                }
                            }
                            loadUrl(url)
                        }
                    },
                    onRelease = { it.destroy() },
                )
            }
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
    var showPage by remember { mutableStateOf(false) }
    var manual by remember { mutableStateOf("") }

    fun finish(key: String) {
        graph.settings.setPlayitSecret(key.trim())
        // playit.gg waits for the new agent to come online before it finishes its setup page.
        graph.tunnels.startAgentAfterLink { graph.tunnels.playitAgent.log.add(it) }
    }

    Text("Link your own playit.gg account", style = MaterialTheme.typography.titleLarge)
    Text("AtrixxNode runs the open-source playit agent on this phone. Your server gets a public address " +
        "without port forwarding and keeps running as long as the phone is on: no 2-hour limit, no ads.\n\n" +
        "Tap Link, sign in to playit.gg (or create a free account), give the agent a name and approve it. " +
        "The page closes by itself when it's done.",
        style = MaterialTheme.typography.bodyMedium)

    Button(enabled = job?.isActive != true, modifier = Modifier.fillMaxWidth(), onClick = {
        val c = PlayitApi.newClaimCode()
        code = c
        showPage = true
        job = scope.launch {
            val api = PlayitApi()
            status = "Waiting for you to approve the agent…"
            val deadline = System.currentTimeMillis() + 20 * 60_000
            var accepted = false
            while (!accepted && System.currentTimeMillis() < deadline) {
                val r = runCatching { api.claimSetup(c) }
                r.onFailure { status = "playit: ${it.message}, retrying" }
                when (r.getOrNull()) {
                    "WaitingForUserVisit" -> status = "Sign in to playit.gg…"
                    "WaitingForUser" -> status = "Approve the agent on the page…"
                    "UserAccepted" -> accepted = true
                    "UserRejected" -> { status = "You rejected the agent. Tap Link to try again."; showPage = false; return@launch }
                }
                if (!accepted) delay(1500)
            }
            status = "Approved, finishing setup…"
            while (System.currentTimeMillis() < deadline) {
                try {
                    val key = api.claimExchange(c)
                    finish(key)
                    status = null
                    showPage = false
                    return@launch
                } catch (e: PlayitException) {
                    status = "Waiting for playit (${e.reason})…"
                } catch (e: Exception) {
                    status = "Error: ${e.message}"
                }
                delay(1500)
            }
            showPage = false
            status = "Timed out. Try again."
        }
    }) { Text("Link playit account") }

    val c = code
    if (showPage && c != null && job?.isActive == true) ClaimPage(
        url = PlayitApi.claimUrl(c),
        status = status,
        onClose = { showPage = false },
        onOpenBrowser = { showPage = false; ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PlayitApi.claimUrl(c)))) },
    )

    if (job?.isActive == true) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        if (c != null && !showPage) {
            Text("Approving in the browser? Just come back here afterwards, the app notices it by itself.",
                style = MaterialTheme.typography.bodySmall)
            Row {
                TextButton(onClick = { showPage = true }) { Text("Show page again") }
                TextButton(onClick = { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PlayitApi.claimUrl(c)))) }) { Text("Open in browser") }
            }
        }
        TextButton(onClick = { job?.cancel(); showPage = false; status = null }) { Text("Cancel") }
    }
    status?.let { Text(it) }

    Text("Advanced: already have an agent secret key?", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 16.dp))
    OutlinedTextField(manual, { manual = it.trim() }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text("Secret key") }, visualTransformation = PasswordVisualTransformation())
    OutlinedButton(enabled = manual.length > 20, onClick = {
        scope.launch {
            runCatching { PlayitApi(manual).agentId() }
                .onSuccess { graph.settings.playitAgentId = it; finish(manual) }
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
    var check by remember { mutableStateOf<String?>(null) }
    var confirmUnlink by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<PlayitTunnel?>(null) }
    val running by graph.tunnels.playitAgent.running.collectAsState()
    val log by graph.tunnels.playitAgent.log.lines.collectAsState()

    fun reload() = scope.launch {
        error = null
        runCatching { graph.tunnels.api().tunnels() }.onSuccess { tunnels = it }
            .onFailure { error = (it as? PlayitException)?.let { e -> PlayitApi.explain(e.reason) } ?: it.message }
    }
    LaunchedEffect(Unit) { reload() }

    Text("playit account linked ✓", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
    Text(if (running) "Agent is running" else "Agent starts automatically with a server that uses playit.",
        style = MaterialTheme.typography.bodyMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            check = "Checking…"
            scope.launch {
                check = runCatching { graph.tunnels.api().agentId() }
                    .fold({ "OK – playit knows this agent ($it)" },
                        { "Problem: " + ((it as? PlayitException)?.let { e -> PlayitApi.explain(e.reason) } ?: it.message) })
            }
        }) { Text("Check connection") }
        if (!running) OutlinedButton(onClick = { graph.tunnels.startAgentAfterLink { graph.tunnels.playitAgent.log.add(it) } }) {
            Text("Start agent")
        }
    }
    check?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    if (log.any { "AgentDisabledOverLimit" in it }) {
        Text("playit disabled this agent: your account has more agents than the free plan allows (every new link creates " +
            "a new agent). Delete the old, unused agents on playit.gg, then restart the server.",
            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        Button(onClick = { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://playit.gg/account/agents"))) }) {
            Text("Manage agents on playit.gg")
        }
    }

    Text("Tunnels of this agent", style = MaterialTheme.typography.titleMedium)
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    when (val t = tunnels) {
        null -> if (error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else -> if (t.isEmpty()) Text("None yet. One is created when you start a server with playit selected.")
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
