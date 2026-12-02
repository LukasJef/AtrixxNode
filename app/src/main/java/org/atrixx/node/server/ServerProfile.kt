package org.atrixx.node.server

import kotlinx.serialization.Serializable

enum class ContentKind { NONE, MODS, PLUGINS }

enum class Loader(
    val display: String,
    val content: ContentKind,
    /** Loader names Modrinth accepts in the `categories` facet. */
    val modrinthLoaders: List<String>,
    /** CurseForge ModLoaderType id, or null when CF has no loader filter for it. */
    val curseLoaderType: Int?,
) {
    VANILLA("Vanilla", ContentKind.NONE, emptyList(), null),
    SNAPSHOT("Snapshot", ContentKind.NONE, emptyList(), null),
    PAPER("Paper · Bukkit/Spigot", ContentKind.PLUGINS, listOf("paper", "spigot", "bukkit"), null),
    PURPUR("Purpur · Bukkit/Spigot", ContentKind.PLUGINS, listOf("purpur", "paper", "spigot", "bukkit"), null),
    FABRIC("Fabric", ContentKind.MODS, listOf("fabric"), 4),
    QUILT("Quilt", ContentKind.MODS, listOf("quilt", "fabric"), 5),
    FORGE("Forge", ContentKind.MODS, listOf("forge"), 1),
    NEOFORGE("NeoForge", ContentKind.MODS, listOf("neoforge"), 6),
    /** Forge/NeoForge/Fabric server that also runs Bukkit plugins. Mods use the flavour's loader. */
    ARCLIGHT("Arclight · mods + plugins", ContentKind.MODS, listOf("neoforge", "forge", "fabric"), null);

    val contentFolder: String get() = if (content == ContentKind.PLUGINS) "plugins" else "mods"
    /** Short name for chips and lists. */
    val short: String get() = display.substringBefore(" ·")
}

enum class TunnelMode { NONE, PLAYIT, FRP }

/** How to launch an installed server. Either a plain jar or Forge-style @argument files. */
@Serializable
data class LaunchSpec(
    val jar: String? = null,
    val argFiles: List<String> = emptyList(),
)

@Serializable
data class FrpSettings(
    val serverAddr: String = "",
    val serverPort: Int = 7000,
    val token: String = "",
    val remotePort: Int = 25565,
    /** Optional public hostname shown to players (your domain pointing at the VPS). */
    val publicHost: String = "",
)

@Serializable
data class ServerProfile(
    val id: String,
    val name: String,
    val loader: Loader,
    val mcVersion: String,
    val loaderVersion: String? = null,
    val javaMajor: Int = 21,
    val ramMb: Int = 2048,
    val port: Int = 25565,
    val launch: LaunchSpec? = null,
    val tunnel: TunnelMode = TunnelMode.NONE,
    val playitTunnelId: String? = null,
    val frp: FrpSettings = FrpSettings(),
    val extraJvmArgs: String = "",
    val autoRestart: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
) {
    val installed: Boolean get() = launch != null

    /** Loader whose mods this server takes (Arclight runs Forge, NeoForge or Fabric mods underneath). */
    val modLoader: Loader get() = if (loader != Loader.ARCLIGHT) loader else when (loaderVersion?.substringBefore('|')) {
        "forge" -> Loader.FORGE
        "fabric" -> Loader.FABRIC
        else -> Loader.NEOFORGE
    }

    /** Arclight also loads Bukkit plugins next to its mods. */
    val takesPlugins: Boolean get() = loader.content == ContentKind.PLUGINS || loader == Loader.ARCLIGHT
}
