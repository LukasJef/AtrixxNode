package org.atrixx.node.runtime

import android.os.Build
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.atrixx.node.BuildConfig
import org.atrixx.node.core.Archives
import org.atrixx.node.core.Http
import org.atrixx.node.core.Paths
import org.atrixx.node.core.Progress
import java.io.File
import java.io.IOException

@Serializable
data class RuntimeAsset(val major: Int = 0, val url: String, val sha256: String? = null, val size: Long = 0) {
    /** Identifies the published build; changes when CI republishes the asset under the same URL. */
    val id: String get() = sha256 ?: url
}

/**
 * runtimes.json, published by CI as an asset of the `runtimes` GitHub release.
 * Java bundles are repacked Termux OpenJDK builds (bionic libc, so they run natively on Android);
 * playitd is cross-compiled from playit-cloud/playit-agent with the Android NDK.
 */
@Serializable
data class RuntimeManifest(
    val java: List<RuntimeAsset> = emptyList(),
    val playit: RuntimeAsset? = null,
)

/** A ready-to-use Java install. */
class JavaRuntime(val major: Int, val home: File) {
    val java: File get() = File(home, "jvm/bin/java")
    fun env(tmp: File): Map<String, String> = mapOf(
        "JAVA_HOME" to File(home, "jvm").path,
        "LD_LIBRARY_PATH" to listOf(
            File(home, "lib"), File(home, "jvm/lib"), File(home, "jvm/lib/server"),
        ).joinToString(":") { it.path },
        "TMPDIR" to tmp.path,
    )
}

class RuntimeManager(private val paths: Paths) {
    private val manifestUrl = "https://github.com/${BuildConfig.GITHUB_REPO}/releases/download/runtimes/runtimes.json"
    private var manifest: RuntimeManifest? = null
    private val lock = Mutex()

    val abiSupported: Boolean get() = Build.SUPPORTED_ABIS.contains("arm64-v8a")

    suspend fun manifest(): RuntimeManifest =
        manifest ?: Http.get<RuntimeManifest>(manifestUrl).also { manifest = it }

    fun installedMajors(): List<Int> = paths.runtimes.listFiles()
        ?.filter { File(it, ".installed").exists() && it.name.startsWith("java-") }
        ?.mapNotNull { it.name.removePrefix("java-").toIntOrNull() }
        ?.sorted() ?: emptyList()

    /**
     * Picks the Java major to use for a server that needs [required].
     * Java 8/16 servers run on 17 (best effort: works for vanilla/Paper/Fabric, old Forge may not).
     */
    suspend fun pickMajor(required: Int): Int {
        val available = runCatching { manifest().java.map { it.major } }.getOrElse { installedMajors() }.sorted()
        val wanted = if (required < 17) 17 else required
        return available.firstOrNull { it >= wanted } ?: available.lastOrNull()
            ?: throw IOException("No Java runtime available (check your internet connection)")
    }

    suspend fun ensureJava(major: Int, log: (String) -> Unit, progress: Progress): JavaRuntime = lock.withLock {
        if (!abiSupported) throw IOException("This phone is not 64-bit ARM (arm64-v8a). AtrixxNode needs an arm64 device.")
        val dir = File(paths.runtimes, "java-$major")
        val marker = File(dir, ".installed")
        // Offline: keep using whatever is installed. Online: re-download when the published bundle changed.
        val published = runCatching { manifest().java.firstOrNull { it.major == major } }.getOrNull()
        if (marker.exists() && (published == null || marker.readText() == published.id)) return JavaRuntime(major, dir)
        val asset = published ?: throw IOException("Java $major is not published in runtimes.json")
        if (marker.exists()) log("Updating Java $major runtime…")
        log("Downloading Java $major runtime (${asset.size / 1_000_000} MB)…")
        val archive = File(paths.downloads, "java-$major.tar.xz")
        Http.download(asset.url, archive, asset.sha256, "SHA-256", progress = progress)
        log("Extracting Java $major…")
        dir.deleteRecursively()
        Archives.extract(archive, dir)
        archive.delete()
        File(dir, "jvm/bin").listFiles()?.forEach { it.setExecutable(true, false) }
        File(dir, "jvm/lib").listFiles()?.filter { it.name == "jspawnhelper" || it.name == "jexec" }
            ?.forEach { it.setExecutable(true, false) }
        marker.writeText(asset.id)
        JavaRuntime(major, dir)
    }

    fun deleteJava(major: Int) = File(paths.runtimes, "java-$major").deleteRecursively()

    /** Downloads (once) the playitd binary. */
    suspend fun ensurePlayit(log: (String) -> Unit): File = lock.withLock {
        val asset = manifest().playit ?: throw IOException("playit agent is not published in runtimes.json")
        val bin = File(paths.bin, "playitd")
        val marker = File(paths.bin, "playitd.version")
        if (bin.exists() && marker.exists() && marker.readText() == asset.id) return bin
        log("Downloading playit agent…")
        Http.download(asset.url, bin, asset.sha256, "SHA-256")
        bin.setExecutable(true, false)
        marker.writeText(asset.id)
        bin
    }

    /** Downloads (once) frpc from the official fatedier/frp GitHub releases (they ship android_arm64 builds). */
    suspend fun ensureFrpc(log: (String) -> Unit): File = lock.withLock {
        val bin = File(paths.bin, "frpc")
        if (bin.exists()) return bin
        val release = Http.getJson("https://api.github.com/repos/fatedier/frp/releases/latest").jsonObject
        val asset = release["assets"]!!.jsonArray.map { it.jsonObject }
            .firstOrNull { it["name"]!!.jsonPrimitive.content.endsWith("_android_arm64.tar.gz") }
            ?: throw IOException("frp release has no android_arm64 build")
        log("Downloading ${asset["name"]!!.jsonPrimitive.content}…")
        val archive = File(paths.downloads, "frp.tar.gz")
        Http.download(asset["browser_download_url"]!!.jsonPrimitive.content, archive)
        val tmp = File(paths.downloads, "frp-x").apply { deleteRecursively() }
        Archives.extract(archive, tmp, stripComponents = 1)
        File(tmp, "frpc").copyTo(bin, overwrite = true)
        bin.setExecutable(true, false)
        tmp.deleteRecursively(); archive.delete()
        bin
    }
}
