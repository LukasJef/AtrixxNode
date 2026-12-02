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
    PAPER("Paper", ContentKind.PLUGINS, listOf("paper", "spigot", "bukkit"), null),
    PURPUR("Purpur", ContentKind.PLUGINS, listOf("purpur", "paper", "spigot", "bukkit"), null),
    FABRIC("Fabric", ContentKind.MODS, listOf("fabric"), 4),
    FORGE("Forge", ContentKind.MODS, listOf("forge"), 1),
    NEOFORGE("NeoForge", ContentKind.MODS, listOf("neoforge"), 6);

    val contentFolder: String get() = if (content == ContentKind.PLUGINS) "plugins" else "mods"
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
}
