package org.atrixx.node.server

/** How a server.properties value is edited in the UI. */
sealed interface PropType {
    /** [inverted]: the switch shows the opposite of the stored value (for friendlier wording). */
    data class Bool(val inverted: Boolean = false) : PropType
    data class Number(val min: Int, val max: Int, val step: Int = 1, val unit: String = "") : PropType
    data class Choice(val options: List<Pair<String, String>>) : PropType
    data object Text : PropType
}

data class PropSpec(
    val key: String,
    val label: String,
    val type: PropType,
    val help: String = "",
    val group: String,
    /** Default shown when server.properties doesn't have the key yet. */
    val default: String? = null,
)

/**
 * Friendly names for the server.properties keys people actually change. Anything not listed here is
 * still editable as raw text under "Advanced".
 */
object PropertyCatalog {
    const val GAMEPLAY = "Gameplay"
    const val PLAYERS = "Players & access"
    const val WORLD = "World"
    const val PERFORMANCE = "Performance"
    const val ADVANCED = "Advanced"

    private val yes = PropType.Bool()

    val specs: List<PropSpec> = listOf(
        PropSpec("difficulty", "Difficulty", PropType.Choice(listOf(
            "peaceful" to "Peaceful", "easy" to "Easy", "normal" to "Normal", "hard" to "Hard")), group = GAMEPLAY, default = "easy"),
        PropSpec("gamemode", "Game mode for new players", PropType.Choice(listOf(
            "survival" to "Survival", "creative" to "Creative", "adventure" to "Adventure", "spectator" to "Spectator")),
            group = GAMEPLAY, default = "survival"),
        PropSpec("force-gamemode", "Force this game mode on every join", yes, group = GAMEPLAY, default = "false"),
        PropSpec("hardcore", "Hardcore (one life, then spectator)", yes, group = GAMEPLAY, default = "false"),
        PropSpec("pvp", "Players can hurt each other (PvP)", yes, group = GAMEPLAY, default = "true"),
        PropSpec("allow-flight", "Allow flying", yes, "Needed by some mods and jetpacks, otherwise players get kicked for flying.",
            group = GAMEPLAY, default = "false"),
        PropSpec("spawn-monsters", "Monsters", yes, group = GAMEPLAY, default = "true"),
        PropSpec("spawn-animals", "Animals", yes, group = GAMEPLAY, default = "true"),
        PropSpec("spawn-npcs", "Villagers", yes, group = GAMEPLAY, default = "true"),
        PropSpec("allow-nether", "Nether", yes, group = GAMEPLAY, default = "true"),
        PropSpec("enable-command-block", "Command blocks", yes, group = GAMEPLAY, default = "false"),
        PropSpec("spawn-protection", "Spawn protection radius", PropType.Number(0, 64, 1, "blocks"),
            "Only operators can build this close to spawn. 0 = off.", group = GAMEPLAY, default = "16"),

        PropSpec("max-players", "Max players", PropType.Number(1, 200), group = PLAYERS, default = "20"),
        PropSpec("online-mode", "Allow cracked (non-premium) players", PropType.Bool(inverted = true),
            "On: players without a bought Minecraft account can join, but anyone can log in under any name " +
                "(use a login plugin). Off: only premium Microsoft accounts.", group = PLAYERS, default = "true"),
        PropSpec("enforce-secure-profile", "Require signed chat", yes,
            "Turn off when cracked players are allowed or chat messages get blocked.", group = PLAYERS, default = "true"),
        PropSpec("white-list", "Whitelist (only listed players can join)", yes, group = PLAYERS, default = "false"),
        PropSpec("enforce-whitelist", "Kick players removed from the whitelist", yes, group = PLAYERS, default = "false"),
        PropSpec("player-idle-timeout", "Kick idle players after", PropType.Number(0, 120, 5, "min"),
            "0 = never.", group = PLAYERS, default = "0"),
        PropSpec("op-permission-level", "Operator power", PropType.Choice(listOf(
            "1" to "1 – bypass spawn protection", "2" to "2 – cheats & command blocks", "3" to "3 – kick/ban", "4" to "4 – everything (stop, save)")),
            group = PLAYERS, default = "4"),
        PropSpec("hide-online-players", "Hide player list in the server browser", yes, group = PLAYERS, default = "false"),
        PropSpec("enable-status", "Show as online in the server list", yes, group = PLAYERS, default = "true"),

        PropSpec("level-seed", "World seed", PropType.Text, "Only used when a new world is generated. Empty = random.", group = WORLD, default = ""),
        PropSpec("level-type", "World type", PropType.Choice(listOf(
            "minecraft:normal" to "Normal", "minecraft:flat" to "Superflat", "minecraft:large_biomes" to "Large biomes",
            "minecraft:amplified" to "Amplified (heavy!)")), "Only used when a new world is generated.", group = WORLD, default = "minecraft:normal"),
        PropSpec("generate-structures", "Generate villages, temples, …", yes, group = WORLD, default = "true"),
        PropSpec("level-name", "World folder", PropType.Text, "Change to switch to another world folder.", group = WORLD, default = "world"),
        PropSpec("max-world-size", "World border radius", PropType.Number(1000, 29_999_984, 1000, "blocks"), group = WORLD, default = "29999984"),
        PropSpec("resource-pack", "Resource pack URL", PropType.Text, "Direct download link to a .zip.", group = WORLD, default = ""),
        PropSpec("require-resource-pack", "Kick players who decline the resource pack", yes, group = WORLD, default = "false"),

        PropSpec("view-distance", "View distance", PropType.Number(2, 32, 1, "chunks"),
            "How far players see. 6–10 is good on phones.", group = PERFORMANCE, default = "10"),
        PropSpec("simulation-distance", "Simulation distance", PropType.Number(2, 32, 1, "chunks"),
            "How far mobs and farms keep running. 4–6 saves a lot of CPU.", group = PERFORMANCE, default = "10"),
        PropSpec("entity-broadcast-range-percentage", "Entity visibility range", PropType.Number(10, 500, 10, "%"),
            group = PERFORMANCE, default = "100"),
        PropSpec("pause-when-empty-seconds", "Pause the world when empty after", PropType.Number(0, 3600, 30, "s"),
            "Saves battery while nobody plays (Minecraft 1.21.2+). 0 = never.", group = PERFORMANCE, default = "60"),
        PropSpec("sync-chunk-writes", "Safer chunk saving (slower)", yes, group = PERFORMANCE, default = "true"),
        PropSpec("network-compression-threshold", "Network compression threshold", PropType.Number(-1, 1024, 64, "bytes"),
            "-1 disables compression.", group = PERFORMANCE, default = "256"),
        PropSpec("max-tick-time", "Watchdog timeout", PropType.Number(-1, 600_000, 10_000, "ms"),
            "Kills the server if one tick hangs this long. -1 disables it (helps slow phones load big modpacks).",
            group = PERFORMANCE, default = "60000"),
    )

    private val byKey = specs.associateBy { it.key }

    /** Keys handled elsewhere in the UI (or by AtrixxNode itself). */
    val hidden = setOf("server-port", "motd", "server-ip", "enable-rcon", "rcon.password", "rcon.port", "query.port")

    fun spec(key: String): PropSpec? = byKey[key]

    val groups = listOf(GAMEPLAY, PLAYERS, WORLD, PERFORMANCE)

    /** server.properties escapes non-ASCII as \\uXXXX; turn that into real text for editing. */
    fun unescape(v: String): String = Regex("""\\u([0-9a-fA-F]{4})""").replace(v.replace("\\n", "\n")) {
        it.groupValues[1].toInt(16).toChar().toString()
    }.replace("\\:", ":").replace("\\=", "=").replace("\\\\", "\\")

    fun escape(v: String): String = buildString {
        v.forEach { c ->
            when {
                c == '\n' -> append("\\n")
                c == '\\' -> append("\\\\")
                c.code < 32 || c.code > 126 -> append("\\u%04x".format(c.code))
                else -> append(c)
            }
        }
    }
}
