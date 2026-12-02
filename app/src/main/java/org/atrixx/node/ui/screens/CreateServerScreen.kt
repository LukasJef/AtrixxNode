package org.atrixx.node.ui.screens

import android.app.ActivityManager
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Tab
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
import org.atrixx.node.content.ContentHit
import org.atrixx.node.content.CurseForge
import org.atrixx.node.content.ModpackImporter
import org.atrixx.node.content.ModpackPlan
import org.atrixx.node.content.Modrinth
import org.atrixx.node.content.Source
import org.atrixx.node.core.Http
import org.atrixx.node.install.Providers
import org.atrixx.node.server.ContentKind
import org.atrixx.node.server.Loader
import org.atrixx.node.server.ServerProfile
import org.atrixx.node.ui.BackTopBar
import org.atrixx.node.ui.formatCount
import java.io.File

/** Suggested max heap: ~60 % of physical RAM, capped at 12 GB. */
fun maxRamMb(ctx: android.content.Context): Int {
    val mi = ActivityManager.MemoryInfo()
    (ctx.getSystemService(ActivityManager::class.java)).getMemoryInfo(mi)
    return ((mi.totalMem / 1_048_576) * 0.6).toInt().coerceIn(1024, 12288)
}

@Composable
fun CreateServerScreen(graph: AppGraph, onBack: () -> Unit, onCreated: (String) -> Unit) {
    var tab by remember { mutableIntStateOf(0) }
    Scaffold(topBar = { BackTopBar("New server", onBack) }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            SecondaryTabRow(selectedTabIndex = tab) {
                Tab(tab == 0, { tab = 0 }, text = { Text("Server") })
                Tab(tab == 1, { tab = 1 }, text = { Text("Modpack") })
            }
            when (tab) {
                0 -> LoaderForm(graph, onCreated)
                else -> ModpackForm(graph, onCreated)
            }
        }
    }
}

@Composable
private fun EulaRow(checked: Boolean, onChange: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onChange)
        Text("I agree to the Minecraft EULA", Modifier.weight(1f))
        TextButton(onClick = { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://aka.ms/MinecraftEULA"))) }) { Text("Read") }
    }
}

@Composable
private fun RamSlider(ram: Int, max: Int, onChange: (Int) -> Unit) {
    Text("RAM: $ram MB", style = MaterialTheme.typography.labelLarge)
    Slider(
        value = ram.toFloat(), onValueChange = { onChange(((it / 256).toInt() * 256).coerceAtLeast(512)) },
        valueRange = 512f..max.toFloat(),
    )
    Text("Phone limit suggestion: $max MB. Modded servers usually need 3–6 GB.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun LoaderForm(graph: AppGraph, onCreated: (String) -> Unit) {
    val ctx = LocalContext.current
    val maxRam = remember { maxRamMb(ctx) }
    var name by remember { mutableStateOf("My server") }
    var loader by remember { mutableStateOf(Loader.PAPER) }
    var versions by remember { mutableStateOf<List<String>>(emptyList()) }
    var mc by remember { mutableStateOf<String?>(null) }
    var loaderVersions by remember { mutableStateOf<List<String>>(emptyList()) }
    var lv by remember { mutableStateOf<String?>(null) }
    var ram by remember { mutableIntStateOf(minOf(if (loader.content == ContentKind.MODS) 4096 else 2048, maxRam)) }
    var eula by remember { mutableStateOf(graph.settings.eulaAccepted) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }

    LaunchedEffect(loader) {
        loading = true; error = null; versions = emptyList(); mc = null
        runCatching { withContext(Dispatchers.IO) { Providers.of(loader).gameVersions() } }
            .onSuccess { versions = it; mc = it.firstOrNull() }
            .onFailure { error = "Can't load versions: ${it.message}" }
        loading = false
    }
    LaunchedEffect(loader, mc) {
        loaderVersions = emptyList(); lv = null
        val v = mc ?: return@LaunchedEffect
        runCatching { withContext(Dispatchers.IO) { Providers.of(loader).loaderVersions(v) } }
            .onSuccess { loaderVersions = it; lv = it.firstOrNull() }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(name, { name = it.take(40) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Text("Type", style = MaterialTheme.typography.labelLarge)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Loader.entries.forEach { l -> FilterChip(selected = loader == l, onClick = { loader = l }, label = { Text(l.short) }) }
        }
        Text(when (loader) {
            Loader.VANILLA -> "Official Mojang server, no mods or plugins."
            Loader.SNAPSHOT -> "Newest Mojang test versions. Worlds may break, back them up!"
            Loader.PAPER -> "Fast server for Bukkit/Spigot/Paper plugins. Runs every Spigot plugin. Best for most people."
            Loader.PURPUR -> "Paper fork with extra gameplay options. Runs Bukkit/Spigot/Paper plugins."
            Loader.FABRIC -> "Lightweight mod loader. Great with performance mods (Lithium, FerriteCore)."
            Loader.QUILT -> "Fabric-compatible mod loader. Runs most Fabric mods too."
            Loader.FORGE -> "Classic mod loader for big modpacks."
            Loader.NEOFORGE -> "Modern Forge successor for 1.20.2+ modpacks."
            Loader.ARCLIGHT -> "Forge / NeoForge / Fabric mods AND Bukkit plugins together. Pick the flavour below. Heavier than Paper."
        }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        Dropdown("Minecraft version", versions, mc) { mc = it }
        if (loaderVersions.isNotEmpty()) {
            val provider = Providers.of(loader)
            Dropdown(if (loader == Loader.ARCLIGHT) "Arclight build" else "${loader.short} version",
                loaderVersions.map(provider::label), lv?.let(provider::label)) { picked ->
                lv = loaderVersions.firstOrNull { provider.label(it) == picked }
            }
        }
        RamSlider(ram, maxRam) { ram = it }
        EulaRow(eula) { eula = it }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(
            enabled = eula && mc != null && name.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                graph.settings.eulaAccepted = true
                val p = ServerProfile(
                    id = graph.repo.newId(), name = name.trim(), loader = loader, mcVersion = mc!!,
                    loaderVersion = lv, ramMb = ram, port = graph.repo.nextPort(),
                )
                graph.servers.create(p)
                onCreated(p.id)
            },
        ) { Text("Create & install") }
    }
}

@Composable
private fun ModpackForm(graph: AppGraph, onCreated: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val maxRam = remember { maxRamMb(ctx) }
    var query by remember { mutableStateOf("") }
    var source by remember { mutableStateOf(Source.MODRINTH) }
    var hits by remember { mutableStateOf<List<ContentHit>>(emptyList()) }
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var ram by remember { mutableIntStateOf(minOf(5120, maxRam)) }
    var eula by remember { mutableStateOf(graph.settings.eulaAccepted) }

    fun search() = scope.launch {
        busy = "Searching…"; error = null
        runCatching {
            withContext(Dispatchers.IO) {
                if (source == Source.MODRINTH) Modrinth.search(query, null, null, ContentKind.MODS, modpack = true)
                else CurseForge.search(query, null, null, ContentKind.MODS, modpack = true)
            }
        }.onSuccess { hits = it }.onFailure { error = it.message }
        busy = null
    }

    fun createFrom(archive: File, nameHint: String?) = scope.launch {
        busy = "Reading modpack…"; error = null
        runCatching {
            val plan: ModpackPlan = withContext(Dispatchers.IO) { ModpackImporter.inspect(archive, graph.paths.tmp) }
            archive.delete()
            val p = ServerProfile(
                id = graph.repo.newId(), name = (nameHint ?: plan.name).take(40), loader = plan.loader,
                mcVersion = plan.mcVersion, loaderVersion = plan.loaderVersion, ramMb = ram, port = graph.repo.nextPort(),
            )
            graph.settings.eulaAccepted = true
            graph.servers.create(p, plan)
            onCreated(p.id)
        }.onFailure { error = it.message }
        busy = null
    }

    fun pick(hit: ContentHit) = scope.launch {
        busy = "Downloading ${hit.title}…"; error = null
        runCatching {
            val file = withContext(Dispatchers.IO) {
                if (hit.source == Source.MODRINTH) Modrinth.versions(hit.id, null, null).first()
                else CurseForge.files(hit.id, null, null).first()
            }
            val url = file.url ?: throw IllegalStateException("The author doesn't allow 3rd-party downloads of this pack. Download it in a browser and import the file.")
            val dest = File(graph.paths.downloads, file.fileName)
            withContext(Dispatchers.IO) { Http.download(url, dest, file.hash, file.hashAlgo) }
            dest
        }.onSuccess { createFrom(it, hit.title) }.onFailure { error = it.message; busy = null }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val dest = File(graph.paths.downloads, "import-${System.currentTimeMillis()}.zip")
            withContext(Dispatchers.IO) { ctx.contentResolver.openInputStream(uri)?.use { i -> dest.outputStream().use { i.copyTo(it) } } }
            createFrom(dest, null)
        }
    }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        RamSlider(ram, maxRam) { ram = it }
        EulaRow(eula) { eula = it }
        OutlinedButton(enabled = eula && busy == null, onClick = { picker.launch(arrayOf("application/zip", "application/x-modrinth-modpack+zip", "application/octet-stream")) },
            modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.FileOpen, null); Spacer(Modifier.padding(4.dp)); Text("Import .mrpack / CurseForge .zip")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(source == Source.MODRINTH, { source = Source.MODRINTH; hits = emptyList() }, { Text("Modrinth") })
            if (CurseForge.available) FilterChip(source == Source.CURSEFORGE, { source = Source.CURSEFORGE; hits = emptyList() }, { Text("CurseForge") })
        }
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Search modpacks") },
            trailingIcon = { Icon(Icons.Default.Search, "Search", Modifier.clickable { search() }) })
        busy?.let { Text(it); LinearProgressIndicator(Modifier.fillMaxWidth()) }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        LaunchedEffect(source) { search() }
        LazyColumn(Modifier.fillMaxWidth()) {
            items(hits, key = { it.source.name + it.id }) { h ->
                ListItem(
                    headlineContent = { Text(h.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text("${h.description}\n${formatCount(h.downloads)} downloads · ${h.author}", maxLines = 3, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.clickable(enabled = eula && busy == null) { pick(h) },
                )
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Dropdown(label: String, options: List<String>, selected: String?, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = selected ?: "", onValueChange = {}, readOnly = true, label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.take(200).forEach { o ->
                DropdownMenuItem(text = { Text(o) }, onClick = { onSelect(o); expanded = false })
            }
        }
    }
}
