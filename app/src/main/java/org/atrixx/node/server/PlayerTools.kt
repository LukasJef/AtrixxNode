package org.atrixx.node.server

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.atrixx.node.core.Http
import java.io.File

data class InvItem(val slot: Int, val id: String, val count: Int) {
    /** "minecraft:diamond_sword" -> "Diamond Sword" */
    val name: String get() = id.substringAfter(':').split('_').joinToString(" ") { it.replaceFirstChar(Char::uppercase) }
}

/** One-tap player actions, shared by the app and the LAN web console. */
enum class PlayerAction(val label: String, val needsConfirm: Boolean = false) {
    HEAL("Heal"), FEED("Feed"), SURVIVAL("Survival"), CREATIVE("Creative"), ADVENTURE("Adventure"), SPECTATOR("Spectator"),
    OP("Make operator"), DEOP("Remove operator"), KICK("Kick"), BAN("Ban", true), KILL("Kill", true), CLEAR("Clear inventory", true);

    fun commands(player: String): List<String> = when (this) {
        HEAL -> listOf("effect give $player minecraft:instant_health 1 4 true", "effect give $player minecraft:regeneration 5 2 true")
        FEED -> listOf("effect give $player minecraft:saturation 1 10 true")
        SURVIVAL -> listOf("gamemode survival $player")
        CREATIVE -> listOf("gamemode creative $player")
        ADVENTURE -> listOf("gamemode adventure $player")
        SPECTATOR -> listOf("gamemode spectator $player")
        OP -> listOf("op $player")
        DEOP -> listOf("deop $player")
        KICK -> listOf("kick $player")
        BAN -> listOf("ban $player")
        KILL -> listOf("kill $player")
        CLEAR -> listOf("clear $player")
    }
}

object PlayerTools {
    private val nameRegex = Regex("""^\w{2,16}$""")
    fun validName(n: String) = nameRegex.matches(n)

    /** Asks the running server for [player]'s inventory via `data get entity`. */
    suspend fun inventory(inst: ServerInstance, player: String): List<InvItem>? {
        if (!validName(player)) return null
        val line = inst.query("data get entity $player Inventory") {
            it.contains("$player has the following entity data") || it.contains("No entity was found") || it.contains("Found no elements")
        } ?: return null
        val data = line.substringAfter("entity data: ", "")
        return parseItems(data)
    }

    /**
     * Parses the SNBT list Minecraft prints, e.g. `[{Slot: 0b, id: "minecraft:stone", count: 64}, …]`
     * (older versions use `Count: 64b`). Nested components are skipped by bracket depth.
     */
    fun parseItems(snbt: String): List<InvItem> {
        val s = snbt.trim()
        if (!s.startsWith("[")) return emptyList()
        val items = mutableListOf<String>()
        var depth = 0
        var start = -1
        var inString = false
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (inString) {
                if (c == '\\') i++ else if (c == '"') inString = false
            } else when (c) {
                '"' -> inString = true
                '{' -> { if (depth == 1) start = i; depth++ }
                '}' -> { depth--; if (depth == 1 && start >= 0) { items += s.substring(start, i + 1); start = -1 } }
                '[' -> depth++
                ']' -> depth--
            }
            i++
        }
        val slotR = Regex("""\bSlot:\s*(-?\d+)b?""")
        val idR = Regex("""\bid:\s*"([^"]+)"""")
        val countR = Regex("""\b[Cc]ount:\s*(\d+)""")
        return items.mapNotNull { item ->
            // Only look at the top level of the item so nested ids (e.g. in shulker contents) don't win.
            val top = topLevel(item)
            val id = idR.find(top)?.groupValues?.get(1) ?: return@mapNotNull null
            InvItem(slotR.find(top)?.groupValues?.get(1)?.toIntOrNull() ?: -1, id, countR.find(top)?.groupValues?.get(1)?.toIntOrNull() ?: 1)
        }
    }

    /** Text of an SNBT compound with nested {…}/[…] removed. */
    private fun topLevel(item: String): String = buildString {
        var depth = 0
        var inString = false
        item.forEachIndexed { idx, c ->
            if (inString) { if (depth <= 1) append(c); if (c == '"' && item.getOrNull(idx - 1) != '\\') inString = false; return@forEachIndexed }
            when (c) {
                '{', '[' -> { depth++; if (depth == 1) append(c) }
                '}', ']' -> { if (depth == 1) append(c); depth-- }
                '"' -> { inString = true; if (depth <= 1) append(c) }
                else -> if (depth <= 1) append(c)
            }
        }
    }

    /** Names from ops.json / banned-players.json / whitelist.json. */
    fun listFile(serverDir: File, name: String): List<String> = runCatching {
        (Http.json.parseToJsonElement(File(serverDir, name).readText()) as JsonArray)
            .mapNotNull { it.jsonObject["name"]?.jsonPrimitive?.contentOrNull }
    }.getOrDefault(emptyList())
}
