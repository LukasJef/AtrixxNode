package org.atrixx.node.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.atrixx.node.AppGraph
import org.atrixx.node.server.Dimension
import org.atrixx.node.server.InvItem
import org.atrixx.node.server.PlayerAction
import org.atrixx.node.server.PlayerTools
import org.atrixx.node.server.ServerProfile
import org.atrixx.node.server.ServerState
import java.io.File

// ------------------------------------------------------------------ Players

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlayersTab(graph: AppGraph, profile: ServerProfile) {
    val inst = remember(profile.id) { graph.servers.instance(profile.id) }
    val state by inst.state.collectAsState()
    val players by inst.players.collectAsState()
    val dir = remember(profile.id) { graph.repo.dir(profile.id) }
    var selected by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var addName by remember { mutableStateOf("") }
    val running = state == ServerState.RUNNING

    LaunchedEffect(running) { if (running) inst.sendCommand("list", echo = false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!running) Text("Start the server to manage players.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        SectionTitle("Online (${players.size}${if (inst.maxPlayers > 0) " / ${inst.maxPlayers}" else ""})")
        if (running && players.isEmpty()) Text("Nobody is online.", style = MaterialTheme.typography.bodySmall)
        players.sorted().forEach { p ->
            ListItem(
                leadingContent = { Icon(Icons.Default.Person, null) },
                headlineContent = { Text(p) },
                supportingContent = { Text("Tap for actions and inventory") },
                modifier = Modifier.padding(0.dp).let { m -> m },
                trailingContent = { TextButton(onClick = { selected = p }) { Text("Manage") } },
            )
        }

        SectionTitle("Add by name")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(addName, { addName = it.filter { c -> c.isLetterOrDigit() || c == '_' }.take(16) },
                Modifier.weight(1f), singleLine = true, label = { Text("Player name") })
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val ok = running && PlayerTools.validName(addName)
            AssistChip(enabled = ok, onClick = { inst.sendCommand("whitelist add $addName"); refresh++ }, label = { Text("Whitelist") })
            AssistChip(enabled = ok, onClick = { inst.sendCommand("op $addName"); refresh++ }, label = { Text("Make operator") })
            AssistChip(enabled = ok, onClick = { inst.sendCommand("pardon $addName"); refresh++ }, label = { Text("Unban") })
        }

        key(refresh) {
            NameList("Operators", PlayerTools.listFile(dir, "ops.json"), "Remove", running) { inst.sendCommand("deop $it"); refresh++ }
            NameList("Whitelist", PlayerTools.listFile(dir, "whitelist.json"), "Remove", running) { inst.sendCommand("whitelist remove $it"); refresh++ }
            NameList("Banned", PlayerTools.listFile(dir, "banned-players.json"), "Unban", running) { inst.sendCommand("pardon $it"); refresh++ }
        }
        OutlinedButton(onClick = { refresh++ }) { Text("Refresh lists") }
    }

    selected?.let { name -> PlayerDialog(graph, profile, name) { selected = null; refresh++ } }
}

@Composable
private fun key(k: Any, content: @Composable () -> Unit) = androidx.compose.runtime.key(k) { content() }

@Composable
private fun NameList(title: String, names: List<String>, action: String, enabled: Boolean, onAction: (String) -> Unit) {
    if (names.isEmpty()) return
    SectionTitle("$title (${names.size})")
    names.forEach { n ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(n, Modifier.weight(1f))
            TextButton(enabled = enabled, onClick = { onAction(n) }) { Text(action) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlayerDialog(graph: AppGraph, profile: ServerProfile, name: String, onClose: () -> Unit) {
    val inst = remember(profile.id) { graph.servers.instance(profile.id) }
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<InvItem>?>(null) }
    var loading by remember { mutableStateOf(true) }
    var confirm by remember { mutableStateOf<PlayerAction?>(null) }
    var message by remember { mutableStateOf("") }
    var done by remember { mutableStateOf<String?>(null) }

    fun loadInv() = scope.launch { loading = true; items = PlayerTools.inventory(inst, name); loading = false }
    LaunchedEffect(name) { loadInv() }

    fun run(a: PlayerAction) {
        a.commands(name).forEach { inst.sendCommand(it) }
        done = "${a.label}: done"
        if (a == PlayerAction.CLEAR) loadInv()
        if (a == PlayerAction.KICK || a == PlayerAction.BAN) onClose()
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PlayerAction.entries.forEach { a ->
                        AssistChip(onClick = { if (a.needsConfirm) confirm = a else run(a) }, label = { Text(a.label) })
                    }
                }
                done?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(message, { message = it }, Modifier.weight(1f), singleLine = true, label = { Text("Private message") })
                    TextButton(enabled = message.isNotBlank(), onClick = { inst.sendCommand("tell $name ${message.trim()}"); message = ""; done = "Message sent" }) { Text("Send") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Inventory", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = { loadInv() }) { Text("Reload") }
                }
                when {
                    loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    items == null -> Text("The server didn't answer. (Works on Minecraft 1.13+ with the /data command.)", style = MaterialTheme.typography.bodySmall)
                    else -> InventoryGrid(items!!)
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
    confirm?.let { a ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("${a.label} $name?") },
            text = { Text(when (a) {
                PlayerAction.BAN -> "$name can't join until you unban them."
                PlayerAction.KILL -> "$name dies and drops their items."
                else -> "All items of $name are deleted. This can't be undone."
            }) },
            confirmButton = { TextButton(onClick = { confirm = null; run(a) }) { Text(a.label) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

/** Hotbar (slots 0–8) last, main inventory (9–35) above it, like in game; armour/offhand listed below. */
@Composable
private fun InventoryGrid(items: List<InvItem>) {
    val bySlot = items.associateBy { it.slot }
    val rows = listOf(9..17, 18..26, 27..35, 0..8)
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        rows.forEach { r ->
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                r.forEach { slot -> Slot(bySlot[slot], Modifier.weight(1f)) }
            }
        }
        val extra = items.filter { it.slot !in 0..35 }
        if (extra.isNotEmpty()) Text("Armour / off-hand: " + extra.joinToString { "${it.name} ×${it.count}" }, style = MaterialTheme.typography.bodySmall)
        if (items.isEmpty()) Text("Empty", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Slot(item: InvItem?, modifier: Modifier) {
    Box(modifier.aspectRatio(1f).background(Color(0xFF2A2F38), RoundedCornerShape(3.dp)).border(1.dp, Color(0xFF3B4250), RoundedCornerShape(3.dp)),
        contentAlignment = Alignment.Center) {
        if (item != null) {
            Text(item.name, fontSize = 7.sp, lineHeight = 8.sp, maxLines = 3, overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center, color = Color.White, modifier = Modifier.padding(1.dp))
            if (item.count > 1) Text("${item.count}", fontSize = 8.sp, color = Color(0xFFFFE066),
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 2.dp))
        }
    }
}

// ------------------------------------------------------------------ World

@Composable
fun WorldTab(graph: AppGraph, profile: ServerProfile) {
    val inst = remember(profile.id) { graph.servers.instance(profile.id) }
    val state by inst.state.collectAsState()
    val world = remember(profile.id) { graph.servers.world(profile.id) }
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf<String?>(null) }
    var confirmDim by remember { mutableStateOf<Dimension?>(null) }
    var confirmAll by remember { mutableStateOf(false) }
    var restoring by remember { mutableStateOf<File?>(null) }
    var deleting by remember { mutableStateOf<File?>(null) }
    var seed by remember { mutableStateOf("") }
    val stopped = state == ServerState.STOPPED || state == ServerState.CRASHED
    val backups = remember(refresh) { world.backups() }
    val ctx = LocalContext.current
    var importing by remember { mutableStateOf<Uri?>(null) }
    val pickWorld = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) importing = uri }

    fun work(label: String, block: suspend () -> String) = scope.launch {
        busy = label; info = null
        info = runCatching { block() }.getOrElse { "Failed: ${it.message}" }
        busy = null; refresh++
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        busy?.let { Text(it); LinearProgressIndicator(Modifier.fillMaxWidth()) }
        info?.let { Text(it, color = MaterialTheme.colorScheme.primary) }

        SectionTitle("Backups")
        Text("Saved to ${graph.paths.backups.path}/${profile.id}. Works while the server is running.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(enabled = busy == null, onClick = {
            work("Backing up…") { val f = graph.servers.backup(profile.id); "Backup saved: ${f.name} (${f.length() / 1_048_576} MB)" }
        }) { Text("Back up world now") }
        backups.forEach { b ->
            ListItem(
                headlineContent = { Text(b.nameWithoutExtension, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                supportingContent = { Text("${b.length() / 1_048_576} MB") },
                trailingContent = {
                    Row {
                        TextButton(enabled = stopped && busy == null, onClick = { restoring = b }) { Text("Restore") }
                        TextButton(enabled = busy == null, onClick = { deleting = b }) { Text("Delete") }
                    }
                },
            )
        }

        SectionTitle("Reset parts of the world")
        if (!stopped) Text("Stop the server first.", color = MaterialTheme.colorScheme.error)
        Text("A reset dimension is generated fresh on the next start. Players, inventories and the other dimensions stay.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        key(refresh) {
            Dimension.entries.forEach { d ->
                val exists = world.exists(d)
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(d.label, style = MaterialTheme.typography.titleSmall)
                            Text(if (exists) "${world.sizeMb(d)} MB" else "Not generated yet", style = MaterialTheme.typography.bodySmall)
                        }
                        OutlinedButton(enabled = stopped && exists && busy == null, onClick = { confirmDim = d }) { Text("Reset") }
                    }
                }
            }
        }

        SectionTitle("Your own world")
        Text("Import a world as a .zip – a singleplayer save (.minecraft/saves/<name>) or a world from another server. It replaces the current world.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(enabled = stopped && busy == null, onClick = { pickWorld.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }) {
            Text("Upload world (.zip)")
        }

        SectionTitle("New world")
        OutlinedTextField(seed, { seed = it.take(40) }, label = { Text("Seed (empty = random)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Button(enabled = stopped && busy == null, onClick = { confirmAll = true },
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("Delete the whole world") }
    }

    confirmDim?.let { d ->
        AlertDialog(
            onDismissRequest = { confirmDim = null },
            title = { Text("Reset ${d.label}?") },
            text = { Text("Everything built in the ${d.label} is deleted and it generates anew. Make a backup first if unsure.") },
            confirmButton = { TextButton(onClick = {
                confirmDim = null
                work("Resetting ${d.label}…") { withContext(Dispatchers.IO) { world.reset(d) }; "${d.label} reset. It generates on the next start." }
            }) { Text("Reset") } },
            dismissButton = { TextButton(onClick = { confirmDim = null }) { Text("Cancel") } },
        )
    }
    if (confirmAll) AlertDialog(
        onDismissRequest = { confirmAll = false },
        title = { Text("Delete the whole world?") },
        text = { Text("All dimensions, player inventories and progress of \"${world.levelName}\" are deleted. Backups stay. This can't be undone.") },
        confirmButton = { TextButton(onClick = {
            confirmAll = false
            work("Deleting world…") { withContext(Dispatchers.IO) { world.resetAll(seed.trim()) }; "World deleted. A new one is generated on the next start." }
        }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { confirmAll = false }) { Text("Cancel") } },
    )
    importing?.let { uri ->
        AlertDialog(
            onDismissRequest = { importing = null },
            title = { Text("Replace the world?") },
            text = { Text("The current world \"${world.levelName}\" is replaced with the uploaded one. Make a backup first if you want to keep it.") },
            confirmButton = { TextButton(onClick = {
                importing = null
                work("Importing world…") {
                    withContext(Dispatchers.IO) {
                        val tmp = File(graph.paths.downloads, "world-import-${System.currentTimeMillis()}.zip")
                        try {
                            ctx.contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                                ?: error("Can't read the file")
                            world.importWorld(tmp)
                        } finally { tmp.delete() }
                    }
                    "World imported. Start the server to play it."
                }
            }) { Text("Replace") } },
            dismissButton = { TextButton(onClick = { importing = null }) { Text("Cancel") } },
        )
    }
    restoring?.let { b ->
        AlertDialog(
            onDismissRequest = { restoring = null },
            title = { Text("Restore ${b.nameWithoutExtension}?") },
            text = { Text("The current world is replaced by this backup.") },
            confirmButton = { TextButton(onClick = {
                restoring = null
                work("Restoring…") { withContext(Dispatchers.IO) { world.restore(b) }; "Backup restored." }
            }) { Text("Restore") } },
            dismissButton = { TextButton(onClick = { restoring = null }) { Text("Cancel") } },
        )
    }
    deleting?.let { b ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete backup?") },
            text = { Text("${b.name} is deleted permanently.") },
            confirmButton = { TextButton(onClick = { deleting = null; b.delete(); refresh++ }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}
