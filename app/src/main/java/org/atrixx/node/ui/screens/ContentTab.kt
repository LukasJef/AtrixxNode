package org.atrixx.node.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.atrixx.node.AppGraph
import org.atrixx.node.content.ContentFile
import org.atrixx.node.content.ContentHit
import org.atrixx.node.content.ContentInstaller
import org.atrixx.node.content.CurseForge
import org.atrixx.node.content.Modrinth
import org.atrixx.node.content.Source
import org.atrixx.node.server.ServerProfile
import org.atrixx.node.ui.formatCount
import java.io.File

@Composable
fun ContentTab(graph: AppGraph, profile: ServerProfile) {
    var mode by remember { mutableIntStateOf(0) }
    val word = profile.loader.contentFolder.replaceFirstChar { it.uppercase() }
    Column(Modifier.fillMaxSize()) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(12.dp)) {
            SegmentedButton(mode == 0, { mode = 0 }, SegmentedButtonDefaults.itemShape(0, 2)) { Text("Installed") }
            SegmentedButton(mode == 1, { mode = 1 }, SegmentedButtonDefaults.itemShape(1, 2)) { Text("Browse $word") }
        }
        if (mode == 0) InstalledList(graph, profile) else BrowseList(graph, profile)
    }
}

@Composable
private fun InstalledList(graph: AppGraph, profile: ServerProfile) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val installer = remember(profile) { ContentInstaller(graph.repo.dir(profile.id), profile) }
    var refresh by remember { mutableIntStateOf(0) }
    val items = remember(refresh) { installer.installed() }
    var toDelete by remember { mutableStateOf<File?>(null) }
    val folder = File(graph.repo.dir(profile.id), profile.loader.contentFolder)

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        scope.launch(Dispatchers.IO) {
            uris.forEach { uri ->
                val name = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.endsWith(".jar") } ?: "added-${System.currentTimeMillis()}.jar"
                ctx.contentResolver.openInputStream(uri)?.use { i -> File(folder.apply { mkdirs() }, name).outputStream().use { i.copyTo(it) } }
            }
            refresh++
        }
    }

    Column(Modifier.fillMaxSize()) {
        TextButton(onClick = { picker.launch(arrayOf("application/java-archive", "application/octet-stream", "*/*")) }, modifier = Modifier.padding(horizontal = 8.dp)) {
            Icon(Icons.Default.Add, null); Text(" Add .jar from phone")
        }
        if (items.isEmpty()) Text("Nothing installed yet.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn {
            items(items, key = { it.first.name }) { (file, meta) ->
                val enabled = !file.name.endsWith(".disabled")
                ListItem(
                    headlineContent = { Text(meta?.title?.ifBlank { null } ?: file.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(listOfNotNull(meta?.versionName, meta?.source?.name?.lowercase(), file.name).joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    trailingContent = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(enabled, { installer.toggle(file); refresh++ })
                            IconButton(onClick = { toDelete = file }) { Icon(Icons.Default.Delete, "Remove") }
                        }
                    },
                )
            }
        }
    }
    toDelete?.let { f ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text("Remove ${f.name}?") },
            text = { Text("The file will be deleted from the server. Restart the server to apply.") },
            confirmButton = { TextButton(onClick = { installer.remove(f); toDelete = null; refresh++ }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun BrowseList(graph: AppGraph, profile: ServerProfile) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val installer = remember(profile) { ContentInstaller(graph.repo.dir(profile.id), profile) }
    var source by remember { mutableStateOf(Source.MODRINTH) }
    var query by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<ContentHit>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<ContentHit?>(null) }
    var files by remember { mutableStateOf<List<ContentFile>>(emptyList()) }

    fun search() = scope.launch {
        busy = true; status = null
        runCatching {
            withContext(Dispatchers.IO) {
                when (source) {
                    Source.MODRINTH -> Modrinth.search(query, profile.loader, profile.mcVersion, profile.loader.content)
                    Source.CURSEFORGE -> CurseForge.search(query, profile.loader, profile.mcVersion, profile.loader.content)
                }
            }
        }.onSuccess { hits = it; if (it.isEmpty()) status = "No results for ${profile.loader.display} ${profile.mcVersion}" }
            .onFailure { status = "Search failed: ${it.message}" }
        busy = false
    }
    LaunchedEffect(source) { search() }

    fun open(hit: ContentHit) = scope.launch {
        selected = hit; files = emptyList(); busy = true
        runCatching {
            withContext(Dispatchers.IO) {
                when (hit.source) {
                    Source.MODRINTH -> Modrinth.versions(hit.id, profile.loader, profile.mcVersion)
                    Source.CURSEFORGE -> CurseForge.files(hit.id, profile.loader, profile.mcVersion)
                }
            }
        }.onSuccess { files = it }.onFailure { status = it.message }
        busy = false
    }

    fun install(hit: ContentHit, file: ContentFile) = scope.launch {
        selected = null; busy = true; status = "Installing ${hit.title}…"
        runCatching { withContext(Dispatchers.IO) { installer.install(file, hit.title) { status = it } } }
            .onSuccess { status = "Installed ${it.size} file(s): ${it.joinToString()}. Restart the server to load them." }
            .onFailure { status = it.message }
        busy = false
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(source == Source.MODRINTH, { source = Source.MODRINTH }, { Text("Modrinth") })
            if (CurseForge.available) FilterChip(source == Source.CURSEFORGE, { source = Source.CURSEFORGE }, { Text("CurseForge") })
        }
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("Search for ${profile.loader.display} ${profile.mcVersion}") },
            trailingIcon = { IconButton(onClick = { search() }) { Icon(Icons.Default.Search, "Search") } })
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        LazyColumn(Modifier.weight(1f)) {
            items(hits, key = { it.source.name + it.id }) { h ->
                ListItem(
                    headlineContent = { Text(h.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text("${h.description}\n${formatCount(h.downloads)} downloads · ${h.author}", maxLines = 3, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.clickable(enabled = !busy) { open(h) },
                )
            }
        }
    }

    selected?.let { hit ->
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(hit.title) },
            text = {
                Column {
                    if (files.isEmpty() && !busy) Text("No version for ${profile.loader.display} ${profile.mcVersion}.")
                    LazyColumn {
                        items(files.take(15), key = { it.fileId }) { f ->
                            ListItem(
                                headlineContent = { Text(f.versionName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                supportingContent = { Text(if (f.url == null) "${f.fileName} · manual download only" else f.fileName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                modifier = Modifier.clickable { install(hit, f) },
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val url = if (hit.source == Source.MODRINTH) "https://modrinth.com/project/${hit.slug}"
                    else "https://www.curseforge.com/minecraft/mc-mods/${hit.slug}"
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                }) { Text("Open page") }
            },
            dismissButton = { TextButton(onClick = { selected = null }) { Text("Close") } },
        )
    }
}
