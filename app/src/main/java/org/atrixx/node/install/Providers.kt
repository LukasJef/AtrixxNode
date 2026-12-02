package org.atrixx.node.install

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.atrixx.node.core.Http
import org.atrixx.node.core.Progress
import org.atrixx.node.server.LaunchSpec
import org.atrixx.node.server.Loader
import java.io.File
import java.io.IOException

/** Everything an installer needs from the outside world. */
class InstallContext(
    val dir: File,
    val log: (String) -> Unit,
    val progress: Progress,
    /** Runs `java <args>` with the server's runtime in [dir]; returns the exit code. */
    val runJava: suspend (args: List<String>) -> Int,
)

interface LoaderProvider {
    val loader: Loader
    /** Minecraft versions this loader supports, newest first. */
    suspend fun gameVersions(): List<String>
    /** Loader builds for [mc], newest/recommended first. Empty = loader has no separate version. */
    suspend fun loaderVersions(mc: String): List<String> = emptyList()
    suspend fun install(ctx: InstallContext, mc: String, loaderVersion: String?): LaunchSpec
    /** Human-readable form of a loader version for pickers. */
    fun label(loaderVersion: String): String = loaderVersion
}

object Mojang {
    private const val MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
    private var manifestCache: JsonObject? = null
    private val versionCache = mutableMapOf<String, JsonObject>()

    suspend fun manifest(): JsonObject =
        manifestCache ?: Http.getJson(MANIFEST).jsonObject.also { manifestCache = it }

    suspend fun releases(): List<String> = manifest()["versions"]!!.jsonArray
        .map { it.jsonObject }
        .filter { it["type"]?.jsonPrimitive?.content == "release" }
        .map { it["id"]!!.jsonPrimitive.content }

    /** Snapshots, pre-releases and release candidates, newest first. */
    suspend fun snapshots(): List<String> = manifest()["versions"]!!.jsonArray
        .map { it.jsonObject }
        .filter { it["type"]?.jsonPrimitive?.content == "snapshot" }
        .map { it["id"]!!.jsonPrimitive.content }
        .take(60)

    suspend fun versionJson(mc: String): JsonObject = versionCache[mc] ?: run {
        val entry = manifest()["versions"]!!.jsonArray.map { it.jsonObject }
            .firstOrNull { it["id"]!!.jsonPrimitive.content == mc }
            ?: throw IOException("Unknown Minecraft version $mc")
        Http.getJson(entry["url"]!!.jsonPrimitive.content).jsonObject.also { versionCache[mc] = it }
    }

    /** Java major version Mojang declares for [mc] (8 for very old versions). */
    suspend fun javaMajor(mc: String): Int = runCatching {
        versionJson(mc)["javaVersion"]?.jsonObject?.get("majorVersion")?.jsonPrimitive?.int
    }.getOrNull() ?: 8
}

object VanillaProvider : LoaderProvider {
    override val loader = Loader.VANILLA
    override suspend fun gameVersions() = Mojang.releases()
    override suspend fun install(ctx: InstallContext, mc: String, loaderVersion: String?): LaunchSpec {
        val server = Mojang.versionJson(mc)["downloads"]?.jsonObject?.get("server")?.jsonObject
            ?: throw IOException("Minecraft $mc has no dedicated server download")
        ctx.log("Downloading vanilla server $mc")
        Http.download(
            server["url"]!!.jsonPrimitive.content, File(ctx.dir, "server.jar"),
            server["sha1"]?.jsonPrimitive?.content, "SHA-1", progress = ctx.progress,
        )
        return LaunchSpec(jar = "server.jar")
    }
}

object SnapshotProvider : LoaderProvider {
    override val loader = Loader.SNAPSHOT
    override suspend fun gameVersions() = Mojang.snapshots()
    override suspend fun install(ctx: InstallContext, mc: String, loaderVersion: String?) = VanillaProvider.install(ctx, mc, null)
}

object PaperProvider : LoaderProvider {
    private const val API = "https://fill.papermc.io/v3/projects/paper"
    override val loader = Loader.PAPER
    override suspend fun gameVersions(): List<String> =
        Http.getJson(API).jsonObject["versions"]!!.jsonObject.values
            .flatMap { arr -> arr.jsonArray.map { it.jsonPrimitive.content } }
            .filter(::isRelease)
            .sortedVersionsDesc()

    override suspend fun install(ctx: InstallContext, mc: String, loaderVersion: String?): LaunchSpec {
        val build = Http.getJson("$API/versions/$mc/builds/latest").jsonObject
        val dl = build["downloads"]!!.jsonObject["server:default"]!!.jsonObject
        ctx.log("Downloading Paper $mc build ${build["id"]?.jsonPrimitive?.content}")
        Http.download(
            dl["url"]!!.jsonPrimitive.content, File(ctx.dir, "paper.jar"),
            dl["checksums"]?.jsonObject?.get("sha256")?.jsonPrimitive?.content, "SHA-256", progress = ctx.progress,
        )
        return LaunchSpec(jar = "paper.jar")
    }
}

object PurpurProvider : LoaderProvider {
    private const val API = "https://api.purpurmc.org/v2/purpur"
    override val loader = Loader.PURPUR
    override suspend fun gameVersions(): List<String> =
        Http.getJson(API).jsonObject["versions"]!!.jsonArray.map { it.jsonPrimitive.content }
            .filter(::isRelease).sortedVersionsDesc()

    override suspend fun install(ctx: InstallContext, mc: String, loaderVersion: String?): LaunchSpec {
        ctx.log("Downloading Purpur $mc")
        Http.download("$API/$mc/latest/download", File(ctx.dir, "purpur.jar"), progress = ctx.progress)
        return LaunchSpec(jar = "purpur.jar")
    }
}

object FabricProvider : LoaderProvider {
    private const val META = "https://meta.fabricmc.net/v2/versions"
    override val loader = Loader.FABRIC
    override suspend fun gameVersions(): List<String> =
        Http.getJson("$META/game").jsonArray.map { it.jsonObject }
            .filter { it["stable"]?.jsonPrimitive?.content == "true" }
            .map { it["version"]!!.jsonPrimitive.content }

    override suspend fun loaderVersions(mc: String): List<String> =
        Http.getJson("$META/loader/$mc").jsonArray
            .map { it.jsonObject["loader"]!!.jsonObject }
            .sortedByDescending { it["stable"]?.jsonPrimitive?.content == "true" }
            .map { it["version"]!!.jsonPrimitive.content }

    override suspend fun install(ctx: InstallContext, mc: String, loaderVersion: String?): LaunchSpec {
        val lv = loaderVersion ?: loaderVersions(mc).firstOrNull() ?: throw IOException("No Fabric loader for $mc")
        val installer = Http.getJson("$META/installer").jsonArray.map { it.jsonObject }
            .first { it["stable"]?.jsonPrimitive?.content == "true" }["version"]!!.jsonPrimitive.content
        ctx.log("Downloading Fabric server launcher (loader $lv, installer $installer)")
        Http.download("$META/loader/$mc/$lv/$installer/server/jar", File(ctx.dir, "fabric-server-launch.jar"), progress = ctx.progress)
        // The launcher fetches the vanilla jar itself on first start; pre-fetch it so the first boot works offline-ish.
        runCatching { VanillaProvider.install(ctx, mc, null) }
        return LaunchSpec(jar = "fabric-server-launch.jar")
    }
}

object QuiltProvider : LoaderProvider {
    private const val META = "https://meta.quiltmc.org/v3/versions"
    private const val INSTALLER = "https://maven.quiltmc.org/repository/release/org/quiltmc/quilt-installer"
    override val loader = Loader.QUILT
    override suspend fun gameVersions(): List<String> =
        Http.getJson("$META/game").jsonArray.map { it.jsonObject }
            .filter { it["stable"]?.jsonPrimitive?.content == "true" }
            .map { it["version"]!!.jsonPrimitive.content }

    override suspend fun loaderVersions(mc: String): List<String> {
        val all = Http.getJson("$META/loader/$mc").jsonArray
            .map { it.jsonObject["loader"]!!.jsonObject["version"]!!.jsonPrimitive.content }
        return all.filter { !it.contains("beta") }.sortedVersionsDesc() + all.filter { it.contains("beta") }.sortedVersionsDesc()
    }

    override suspend fun install(ctx: InstallContext, mc: String, loaderVersion: String?): LaunchSpec {
        val lv = loaderVersion ?: loaderVersions(mc).firstOrNull() ?: throw IOException("No Quilt loader for $mc")
        val iv = Regex("<release>([^<]+)</release>").find(Http.getText("$INSTALLER/maven-metadata.xml"))?.groupValues?.get(1)
            ?: throw IOException("Can't find the Quilt installer")
        val installer = File(ctx.dir, "quilt-installer.jar")
        ctx.log("Downloading Quilt installer $iv")
        Http.download("$INSTALLER/$iv/quilt-installer-$iv.jar", installer, progress = ctx.progress)
        ctx.log("Installing Quilt loader $lv for $mc…")
        val code = ctx.runJava(listOf("-jar", installer.name, "install", "server", mc, lv, "--download-server", "--install-dir=."))
        installer.delete()
        if (code != 0) throw IOException("Quilt installer exited with code $code")
        if (!File(ctx.dir, "quilt-server-launch.jar").exists()) throw IOException("Quilt installer finished but quilt-server-launch.jar is missing")
        return LaunchSpec(jar = "quilt-server-launch.jar")
    }
}

/**
 * Arclight (github.com/IzzelAliz/Arclight): Forge/NeoForge/Fabric + Bukkit plugins in one server.
 * Loader versions are encoded as "flavour|release tag|asset name".
 */
object ArclightProvider : LoaderProvider {
    private const val API = "https://api.github.com/repos/IzzelAliz/Arclight/releases?per_page=60"
    private val assetRegex = Regex("""^arclight-(forge|neoforge|fabric)-(\d+(?:\.\d+)+)-(.+)\.jar$""")
    override val loader = Loader.ARCLIGHT

    private data class Build(val flavour: String, val mc: String, val tag: String, val asset: String, val url: String)
    private var cache: List<Build>? = null

    private suspend fun builds(): List<Build> = cache ?: Http.getJson(API).jsonArray.map { it.jsonObject }.flatMap { r ->
        val tag = r["tag_name"]!!.jsonPrimitive.content
        r["assets"]!!.jsonArray.map { it.jsonObject }.mapNotNull { a ->
            val name = a["name"]!!.jsonPrimitive.content
            assetRegex.find(name)?.let { m ->
                Build(m.groupValues[1], m.groupValues[2], tag, name, a["browser_download_url"]!!.jsonPrimitive.content)
            }
        }
    }.also { cache = it }

    override suspend fun gameVersions(): List<String> = builds().map { it.mc }.distinct().sortedVersionsDesc()

    override suspend fun loaderVersions(mc: String): List<String> {
        // NeoForge first (most maintained), stable releases before snapshots, newest first (API order).
        val order = listOf("neoforge", "forge", "fabric")
        return builds().filter { it.mc == mc }
            .sortedWith(compareBy({ it.tag.contains("SNAPSHOT") }, { order.indexOf(it.flavour) }))
            .map { "${it.flavour}|${it.tag}|${it.asset}" }
    }

    override fun label(loaderVersion: String): String {
        val (flavour, tag) = loaderVersion.split('|').let { it[0] to it.getOrElse(1) { "" } }
        val pretty = mapOf("neoforge" to "NeoForge", "forge" to "Forge", "fabric" to "Fabric")[flavour] ?: flavour
        return "$pretty · $tag"
    }

    override suspend fun install(ctx: InstallContext, mc: String, loaderVersion: String?): LaunchSpec {
        val lv = loaderVersion ?: loaderVersions(mc).firstOrNull() ?: throw IOException("No Arclight build for $mc")
        val asset = lv.split('|').getOrNull(2)
        val build = builds().firstOrNull { it.asset == asset } ?: throw IOException("Arclight build $lv is no longer published")
        ctx.log("Downloading ${build.asset}")
        Http.download(build.url, File(ctx.dir, "arclight.jar"), progress = ctx.progress)
        ctx.log("Arclight downloads its ${label(lv).substringBefore(" ·")} libraries on the first start; that takes a few minutes.")
        return LaunchSpec(jar = "arclight.jar")
    }
}

/** Shared logic for Forge and NeoForge: download installer, run `--installServer`, detect launch files. */
abstract class ForgeLikeProvider : LoaderProvider {
    abstract fun installerUrl(fullVersion: String): String
    abstract fun fullVersion(mc: String, loaderVersion: String): String
    abstract fun argsFileDir(fullVersion: String): String

    override suspend fun install(ctx: InstallContext, mc: String, loaderVersion: String?): LaunchSpec {
        val lv = loaderVersion ?: loaderVersions(mc).firstOrNull() ?: throw IOException("No ${loader.display} build for $mc")
        val full = fullVersion(mc, lv)
        val installer = File(ctx.dir, "installer.jar")
        ctx.log("Downloading ${loader.display} installer $full")
        Http.download(installerUrl(full), installer, progress = ctx.progress)
        ctx.log("Running ${loader.display} installer (this can take several minutes on a phone)…")
        val code = ctx.runJava(listOf("-jar", installer.name, "--installServer"))
        if (code != 0) throw IOException("${loader.display} installer exited with code $code")
        installer.delete()
        File(ctx.dir, "installer.jar.log").delete()

        val unixArgs = File(ctx.dir, "${argsFileDir(full)}/unix_args.txt")
        if (unixArgs.exists()) {
            return LaunchSpec(argFiles = listOf(unixArgs.relativeTo(ctx.dir).path))
        }
        // Legacy Forge (<= 1.16): a runnable forge-*.jar in the server dir.
        val jar = ctx.dir.listFiles()?.firstOrNull {
            it.name.endsWith(".jar") && it.name.startsWith(if (loader == Loader.FORGE) "forge-" else "neoforge-") && !it.name.contains("installer")
        } ?: throw IOException("Installer finished but no launch files were found")
        return LaunchSpec(jar = jar.name)
    }
}

object ForgeProvider : ForgeLikeProvider() {
    private const val MAVEN = "https://maven.minecraftforge.net/net/minecraftforge/forge"
    override val loader = Loader.FORGE
    private var allVersions: List<String>? = null

    private suspend fun all(): List<String> = allVersions ?: Regex("<version>([^<]+)</version>")
        .findAll(Http.getText("$MAVEN/maven-metadata.xml")).map { it.groupValues[1] }.toList()
        .also { allVersions = it }

    override suspend fun gameVersions(): List<String> =
        all().map { it.substringBefore('-') }.distinct().filter(::isRelease).sortedVersionsDesc()

    override suspend fun loaderVersions(mc: String): List<String> {
        val promos = runCatching {
            Http.getJson("https://files.minecraftforge.net/net/minecraftforge/forge/promotions_slim.json")
                .jsonObject["promos"]!!.jsonObject
        }.getOrNull()
        val recommended = promos?.get("$mc-recommended")?.jsonPrimitive?.content
        val list = all().filter { it.startsWith("$mc-") }
            .map { it.removePrefix("$mc-") }
            .filter { !it.contains('-') } // skip odd legacy branch builds
            .sortedVersionsDesc()
        return if (recommended != null && recommended in list) listOf(recommended) + (list - recommended) else list
    }

    override fun fullVersion(mc: String, loaderVersion: String) = "$mc-$loaderVersion"
    override fun installerUrl(fullVersion: String) = "$MAVEN/$fullVersion/forge-$fullVersion-installer.jar"
    override fun argsFileDir(fullVersion: String) = "libraries/net/minecraftforge/forge/$fullVersion"
}

object NeoForgeProvider : ForgeLikeProvider() {
    private const val MAVEN = "https://maven.neoforged.net/releases/net/neoforged/neoforge"
    override val loader = Loader.NEOFORGE
    private var allVersions: List<String>? = null

    private suspend fun all(): List<String> = allVersions ?: Regex("<version>([^<]+)</version>")
        .findAll(Http.getText("$MAVEN/maven-metadata.xml")).map { it.groupValues[1] }.toList()
        .also { allVersions = it }

    /**
     * NeoForge encodes the MC version in its own: 21.1.x -> 1.21.1, 20.4.x -> 1.20.4,
     * and since the 2026 year-based scheme 26.1.2.x -> 26.1.2, 26.3.0.x -> 26.3.
     */
    fun mcFor(neo: String): String? {
        val p = neo.substringBefore('-').split('.').mapNotNull { it.toIntOrNull() }
        if (p.size < 3) return null
        return if (p[0] >= 26) {
            if (p.size >= 4 && p[2] != 0) "${p[0]}.${p[1]}.${p[2]}" else "${p[0]}.${p[1]}"
        } else {
            if (p[1] == 0) "1.${p[0]}" else "1.${p[0]}.${p[1]}"
        }
    }

    override suspend fun gameVersions(): List<String> =
        all().mapNotNull(::mcFor).distinct().sortedVersionsDesc()

    override suspend fun loaderVersions(mc: String): List<String> {
        val matching = all().filter { mcFor(it) == mc }.sortedVersionsDesc()
        // Prefer stable builds over -beta ones.
        return matching.filter { !it.contains("beta") } + matching.filter { it.contains("beta") }
    }

    override fun fullVersion(mc: String, loaderVersion: String) = loaderVersion
    override fun installerUrl(fullVersion: String) = "$MAVEN/$fullVersion/neoforge-$fullVersion-installer.jar"
    override fun argsFileDir(fullVersion: String) = "libraries/net/neoforged/neoforge/$fullVersion"
}

object Providers {
    fun of(loader: Loader): LoaderProvider = when (loader) {
        Loader.VANILLA -> VanillaProvider
        Loader.SNAPSHOT -> SnapshotProvider
        Loader.QUILT -> QuiltProvider
        Loader.ARCLIGHT -> ArclightProvider
        Loader.PAPER -> PaperProvider
        Loader.PURPUR -> PurpurProvider
        Loader.FABRIC -> FabricProvider
        Loader.FORGE -> ForgeProvider
        Loader.NEOFORGE -> NeoForgeProvider
    }
}
