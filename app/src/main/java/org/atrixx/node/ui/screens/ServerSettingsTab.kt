package org.atrixx.node.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.atrixx.node.AppGraph
import org.atrixx.node.server.PropSpec
import org.atrixx.node.server.PropType
import org.atrixx.node.server.PropertyCatalog
import org.atrixx.node.server.ServerProfile
import org.atrixx.node.server.ServerIcon
import org.atrixx.node.server.ServerProperties
import java.io.File

@Composable
fun ServerSettingsTab(graph: AppGraph, profile: ServerProfile, onDeleted: () -> Unit) {
    val ctx = LocalContext.current
    val dir = remember(profile.id) { graph.repo.dir(profile.id) }
    val props = remember(profile.id) { ServerProperties.of(dir) }
    val maxRam = remember { maxRamMb(ctx) }
    var name by remember(profile.id) { mutableStateOf(profile.name) }
    var ram by remember(profile.id) { mutableIntStateOf(profile.ramMb) }
    var port by remember(profile.id) { mutableStateOf(profile.port.toString()) }
    var jvm by remember(profile.id) { mutableStateOf(profile.extraJvmArgs) }
    var autoRestart by remember(profile.id) { mutableStateOf(profile.autoRestart) }
    val values = remember(profile.id) { mutableStateMapOf<String, String>().apply { putAll(props.entries()) } }
    var motd by remember(profile.id) {
        mutableStateOf(TextFieldValue(PropertyCatalog.unescape(values["motd"] ?: "A Minecraft Server")))
    }
    var iconVersion by remember { mutableIntStateOf(0) }
    var confirmDelete by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var openGroup by remember { mutableStateOf<String?>(PropertyCatalog.GAMEPLAY) }
    val generated = props.entries().isNotEmpty()

    val iconPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && ctx.contentResolver.openInputStream(uri)?.use { ServerIcon.save(it, File(dir, "server-icon.png")) } == true) iconVersion++
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("${profile.loader.short} ${profile.mcVersion}" + (profile.loaderVersion?.let { " · ${it.substringBefore('|')}" } ?: "") +
            " · Java ${profile.javaMajor}", style = MaterialTheme.typography.bodyMedium)

        // ---- Look in the server list ----
        SectionTitle("How it looks in the server list")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val icon = remember(iconVersion) {
                File(dir, "server-icon.png").takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path)?.asImageBitmap() }
            }
            Box(Modifier.size(64.dp).background(Color(0xFF1E232B), RoundedCornerShape(6.dp)).clickable { iconPicker.launch("image/*") },
                contentAlignment = Alignment.Center) {
                if (icon != null) Image(icon, "Server icon", Modifier.fillMaxSize())
                else Icon(Icons.Default.Image, "Pick icon", tint = Color.Gray)
            }
            Column(Modifier.weight(1f).background(Color(0xFF101318), RoundedCornerShape(6.dp)).padding(8.dp)) {
                Text(name, color = Color.White, fontSize = 14.sp)
                Text(motdPreview(motd.text), fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 15.sp)
            }
        }
        Row {
            TextButton(onClick = { iconPicker.launch("image/*") }) { Text("Change icon") }
            if (File(dir, "server-icon.png").exists()) TextButton(onClick = { File(dir, "server-icon.png").delete(); iconVersion++ }) { Text("Remove icon") }
        }
        OutlinedTextField(motd, { v -> motd = v.copy(text = v.text.lines().take(2).joinToString("\n")) },
            label = { Text("Description (MOTD), 2 lines") }, modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 2,
            textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace),
            visualTransformation = { t -> TransformedText(motdPreview(t.text, keepCodes = true, base = Color(0xFFDDDDDD)), OffsetMapping.Identity) })
        MotdPalette { code ->
            val sel = motd.selection
            val t = motd.text.substring(0, sel.start) + "§$code" + motd.text.substring(sel.end)
            motd = TextFieldValue(t, TextRange(sel.start + 2))
        }

        // ---- Server ----
        SectionTitle("Server")
        OutlinedTextField(name, { name = it.take(40) }, label = { Text("Name in AtrixxNode") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Text("RAM: $ram MB", style = MaterialTheme.typography.labelLarge)
        Slider(ram.toFloat(), { ram = ((it / 256).toInt() * 256).coerceAtLeast(512) }, valueRange = 512f..maxRam.toFloat())
        OutlinedTextField(port, { port = it.filter(Char::isDigit).take(5) }, label = { Text("Port") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
        SwitchRow("Restart automatically after a crash", null, autoRestart) { autoRestart = it }

        if (!generated) Text("Start the server once to unlock all settings (Minecraft creates server.properties on first start).",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

        // ---- Catalog groups ----
        PropertyCatalog.groups.forEach { group ->
            val specs = PropertyCatalog.specs.filter { it.group == group && (generated || it.default != null) }
                .filter { values.containsKey(it.key) || it.key in setOf("difficulty", "gamemode", "max-players", "pvp", "online-mode", "white-list", "view-distance", "simulation-distance", "level-seed") }
            if (specs.isEmpty()) return@forEach
            GroupHeader(group, openGroup == group) { openGroup = if (openGroup == group) null else group }
            if (openGroup == group) specs.forEach { spec ->
                PropertyEditor(spec, values[spec.key] ?: spec.default ?: "") { values[spec.key] = it }
            }
        }

        // ---- Raw leftovers ----
        val other = values.keys.filter { PropertyCatalog.spec(it) == null && it !in PropertyCatalog.hidden }.sorted()
        if (other.isNotEmpty()) {
            GroupHeader(PropertyCatalog.ADVANCED, openGroup == PropertyCatalog.ADVANCED) {
                openGroup = if (openGroup == PropertyCatalog.ADVANCED) null else PropertyCatalog.ADVANCED
            }
            if (openGroup == PropertyCatalog.ADVANCED) {
                OutlinedTextField(jvm, { jvm = it }, label = { Text("Extra JVM arguments") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                other.forEach { k ->
                    val v = values[k] ?: ""
                    if (v == "true" || v == "false") SwitchRow(k, null, v == "true") { values[k] = it.toString() }
                    else OutlinedTextField(v, { values[k] = it }, label = { Text(k) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            }
        }

        Button(modifier = Modifier.fillMaxWidth(), onClick = {
            graph.repo.update(profile.id) {
                it.copy(name = name.trim().ifBlank { it.name }, ramMb = ram, port = port.toIntOrNull()?.coerceIn(1024, 65535) ?: it.port,
                    extraJvmArgs = jvm.trim(), autoRestart = autoRestart)
            }
            values["motd"] = PropertyCatalog.escape(motd.text)
            values.forEach { (k, v) -> props[k] = v }
            props.save()
            saved = true
        }) { Text(if (saved) "Saved – restart the server to apply" else "Save") }

        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        OutlinedButton(onClick = { graph.servers.install(profile.id) }, modifier = Modifier.fillMaxWidth()) { Text("Reinstall / repair server files") }
        Button(onClick = { confirmDelete = true }, modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("Delete server") }
        Spacer(Modifier.height(24.dp))
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete ${profile.name}?") },
        text = { Text("The world, mods and all files of this server will be permanently deleted. This cannot be undone.") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; graph.servers.delete(profile.id); onDeleted() }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
}

@Composable
fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun GroupHeader(title: String, open: Boolean, onToggle: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onToggle)) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
        }
    }
}

@Composable
fun SwitchRow(label: String, help: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (!help.isNullOrBlank()) Text(help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked, onChange)
    }
}

@Composable
fun Stepper(label: String, help: String?, value: Int, min: Int, max: Int, step: Int, unit: String, onChange: (Int) -> Unit) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (!help.isNullOrBlank()) Text(help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(enabled = value > min, onClick = { onChange((value - step).coerceIn(min, max)) }) { Icon(Icons.Default.Remove, "Less") }
        OutlinedTextField(text, { t ->
            text = t.filter { it.isDigit() || it == '-' }.take(9)
            text.toIntOrNull()?.let { onChange(it.coerceIn(min, max)) }
        }, Modifier.width(88.dp), singleLine = true, suffix = { if (unit.isNotBlank()) Text(unit, fontSize = 10.sp) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        IconButton(enabled = value < max, onClick = { onChange((value + step).coerceIn(min, max)) }) { Icon(Icons.Default.Add, "More") }
    }
}

@Composable
private fun PropertyEditor(spec: PropSpec, value: String, onChange: (String) -> Unit) {
    when (val t = spec.type) {
        is PropType.Bool -> {
            val on = value.equals("true", true)
            SwitchRow(spec.label, spec.help, if (t.inverted) !on else on) { checked ->
                onChange((if (t.inverted) !checked else checked).toString())
            }
        }
        is PropType.Number -> Stepper(spec.label, spec.help, value.toIntOrNull() ?: t.min, t.min, t.max, t.step, t.unit) { onChange(it.toString()) }
        is PropType.Choice -> {
            val labels = t.options.map { it.second }
            val current = t.options.firstOrNull { it.first.equals(value, true) || it.first.removePrefix("minecraft:") == value }?.second ?: value
            Column {
                Dropdown(spec.label, labels, current) { picked -> t.options.firstOrNull { it.second == picked }?.let { onChange(it.first) } }
                if (spec.help.isNotBlank()) Text(spec.help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        PropType.Text -> OutlinedTextField(value, onChange, label = { Text(spec.label) }, singleLine = true,
            supportingText = if (spec.help.isNotBlank()) { { Text(spec.help) } } else null, modifier = Modifier.fillMaxWidth())
    }
}

// ---- MOTD ----

private val mcColors = mapOf(
    '0' to Color(0xFF000000), '1' to Color(0xFF0000AA), '2' to Color(0xFF00AA00), '3' to Color(0xFF00AAAA),
    '4' to Color(0xFFAA0000), '5' to Color(0xFFAA00AA), '6' to Color(0xFFFFAA00), '7' to Color(0xFFAAAAAA),
    '8' to Color(0xFF555555), '9' to Color(0xFF5555FF), 'a' to Color(0xFF55FF55), 'b' to Color(0xFF55FFFF),
    'c' to Color(0xFFFF5555), 'd' to Color(0xFFFF55FF), 'e' to Color(0xFFFFFF55), 'f' to Color(0xFFFFFFFF),
)

/** Renders Minecraft § formatting codes like the multiplayer screen does. */
fun motdPreview(text: String, keepCodes: Boolean = false, base: Color = Color(0xFFAAAAAA)): AnnotatedString = buildAnnotatedString {
    var color = base
    var bold = false; var italic = false; var under = false; var strike = false
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (c == '§' && i + 1 < text.length) {
            when (val code = text[i + 1].lowercaseChar()) {
                in mcColors -> { color = mcColors.getValue(code); bold = false; italic = false; under = false; strike = false }
                'l' -> bold = true
                'o' -> italic = true
                'n' -> under = true
                'm' -> strike = true
                'r' -> { color = base; bold = false; italic = false; under = false; strike = false }
            }
            // In the editor the codes stay visible (dimmed, in the colour they switch to).
            if (keepCodes) {
                pushStyle(SpanStyle(color = color.copy(alpha = 0.55f)))
                append(text, i, i + 2)
                pop()
            }
            i += 2
            continue
        }
        val deco = listOfNotNull(TextDecoration.Underline.takeIf { under }, TextDecoration.LineThrough.takeIf { strike })
        pushStyle(SpanStyle(color = color, fontWeight = if (bold) FontWeight.Bold else null,
            fontStyle = if (italic) FontStyle.Italic else null, textDecoration = TextDecoration.combine(deco)))
        append(c)
        pop()
        i++
    }
}

@Composable
private fun MotdPalette(onInsert: (Char) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        mcColors.forEach { (code, color) ->
            Box(Modifier.size(28.dp).background(color, RoundedCornerShape(4.dp))
                .border(1.dp, Color.Gray, RoundedCornerShape(4.dp)).clickable { onInsert(code) })
        }
        listOf('l' to "B", 'o' to "I", 'n' to "U", 'm' to "S", 'r' to "↺").forEach { (code, label) ->
            Box(Modifier.size(28.dp).border(1.dp, Color.Gray, RoundedCornerShape(4.dp)).clickable { onInsert(code) },
                contentAlignment = Alignment.Center) {
                Text(label, fontWeight = if (code == 'l') FontWeight.Bold else null,
                    fontStyle = if (code == 'o') FontStyle.Italic else null)
            }
        }
    }
}

