package org.atrixx.node.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.atrixx.node.BuildConfig
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Progress callback: bytes done, total bytes (or -1 when unknown). */
typealias Progress = (done: Long, total: Long) -> Unit

class HttpException(val code: Int, message: String) : IOException(message)

object Http {
    /** Modrinth and others ask for an identifying User-Agent. */
    val userAgent = "AtrixxNode/${BuildConfig.VERSION_NAME} (github.com/${BuildConfig.GITHUB_REPO})"

    val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
        isLenient = true
        coerceInputValues = true
    }

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .addInterceptor { chain ->
            val req = chain.request()
            val b = req.newBuilder()
            if (req.header("User-Agent") == null) b.header("User-Agent", userAgent)
            chain.proceed(b.build())
        }
        .build()

    suspend fun getText(url: String, headers: Map<String, String> = emptyMap()): String = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw HttpException(res.code, "GET $url -> HTTP ${res.code}")
            res.body.string()
        }
    }

    suspend fun getJson(url: String, headers: Map<String, String> = emptyMap()): JsonElement =
        json.parseToJsonElement(getText(url, headers))

    suspend inline fun <reified T> get(url: String, headers: Map<String, String> = emptyMap()): T =
        json.decodeFromString(getText(url, headers))

    suspend fun postJson(url: String, body: String, headers: Map<String, String> = emptyMap()): Pair<Int, String> =
        withContext(Dispatchers.IO) {
            val req = Request.Builder().url(url)
                .post(body.toRequestBody("application/json".toMediaType()))
                .apply { headers.forEach { (k, v) -> header(k, v) } }
                .build()
            client.newCall(req).execute().use { res -> res.code to res.body.string() }
        }

    /**
     * Streams [url] into [dest] (via a .part file), verifying an optional hash.
     * [hashAlgo] is e.g. "SHA-1", "SHA-256", "SHA-512".
     */
    suspend fun download(
        url: String,
        dest: File,
        expectedHash: String? = null,
        hashAlgo: String = "SHA-1",
        headers: Map<String, String> = emptyMap(),
        progress: Progress? = null,
    ): File = withContext(Dispatchers.IO) {
        dest.parentFile?.mkdirs()
        if (expectedHash != null && dest.exists() && hashFile(dest, hashAlgo).equals(expectedHash, true)) {
            return@withContext dest
        }
        val part = File(dest.parentFile, dest.name + ".part")
        val req = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw HttpException(res.code, "Download $url -> HTTP ${res.code}")
            val total = res.body.contentLength()
            val md = expectedHash?.let { MessageDigest.getInstance(hashAlgo) }
            res.body.byteStream().use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var lastReport = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        md?.update(buf, 0, n)
                        done += n
                        if (progress != null && done - lastReport > 256 * 1024) {
                            lastReport = done
                            progress(done, total)
                            currentCoroutineContext().ensureActive()
                        }
                    }
                    progress?.invoke(done, total)
                }
            }
            if (md != null) {
                val actual = md.digest().toHex()
                if (!actual.equals(expectedHash, true)) {
                    part.delete()
                    throw IOException("Checksum mismatch for ${dest.name}: expected $expectedHash, got $actual")
                }
            }
        }
        if (dest.exists()) dest.delete()
        if (!part.renameTo(dest)) throw IOException("Cannot move ${part.name} to ${dest.name}")
        dest
    }

    fun hashFile(f: File, algo: String): String {
        val md = MessageDigest.getInstance(algo)
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf); if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().toHex()
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
}
