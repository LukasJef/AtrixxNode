package org.atrixx.node.content

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add
import org.atrixx.node.BuildConfig
import org.atrixx.node.core.Http
import org.atrixx.node.server.ContentKind
import org.atrixx.node.server.Loader
import java.net.URLEncoder

enum class Source { MODRINTH, CURSEFORGE }

data class ContentHit(
    val source: Source,
    val id: String,
    val slug: String,
    val title: String,
    val description: String,
    val author: String,
    val downloads: Long,
    val iconUrl: String?,
)

data class ContentFile(
    val source: Source,
    val projectId: String,
    val fileId: String,
    val versionName: String,
    val fileName: String,
    val url: String?,
    val hash: String?,
    val hashAlgo: String,
    /** Required dependencies (same source). */
    val requiredDeps: List<DepRef>,
)

/** A required dependency: a project, optionally pinned to an exact version/file. */
data class DepRef(val projectId: String?, val versionId: String? = null)

object Modrinth {
    private const val API = "https://api.modrinth.com/v2"
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** [kind] picks project_type; [loader] and [mc] filter compatibility; [modpack] searches modpacks instead. */
    suspend fun search(query: String, loader: Loader?, mc: String?, kind: ContentKind, modpack: Boolean = false, offset: Int = 0): List<ContentHit> {
        val facets = buildList {
            add(listOf(if (modpack) "project_type:modpack" else if (kind == ContentKind.PLUGINS) "project_type:plugin" else "project_type:mod"))
            if (!modpack && loader != null && loader.modrinthLoaders.isNotEmpty()) add(loader.modrinthLoaders.map { "categories:$it" })
            if (mc != null) add(listOf("versions:$mc"))
            add(listOf("server_side:required", "server_side:optional"))
        }
        val facetJson = facets.joinToString(",", "[", "]") { g -> g.joinToString(",", "[", "]") { "\"$it\"" } }
        val url = "$API/search?query=${enc(query)}&limit=30&offset=$offset&index=${if (query.isBlank()) "downloads" else "relevance"}&facets=${enc(facetJson)}"
        return Http.getJson(url).jsonObject["hits"]!!.jsonArray.map { it.jsonObject }.map { h ->
            ContentHit(
                Source.MODRINTH,
                id = h["project_id"]!!.jsonPrimitive.content,
                slug = h["slug"]?.jsonPrimitive?.contentOrNull ?: "",
                title = h["title"]?.jsonPrimitive?.contentOrNull ?: "",
                description = h["description"]?.jsonPrimitive?.contentOrNull ?: "",
                author = h["author"]?.jsonPrimitive?.contentOrNull ?: "",
                downloads = h["downloads"]?.jsonPrimitive?.longOrNull ?: 0,
                iconUrl = h["icon_url"]?.jsonPrimitive?.contentOrNull?.ifBlank { null },
            )
        }
    }

    suspend fun versions(projectId: String, loader: Loader?, mc: String?): List<ContentFile> {
        val params = buildList {
            if (loader != null && loader.modrinthLoaders.isNotEmpty())
                add("loaders=" + enc(loader.modrinthLoaders.joinToString(",", "[", "]") { "\"$it\"" }))
            if (mc != null) add("game_versions=" + enc("[\"$mc\"]"))
        }.joinToString("&")
        return Http.getJson("$API/project/$projectId/version?$params").jsonArray.map { it.jsonObject }.mapNotNull(::toFile)
    }

    /**
     * Of the given jar SHA-1 hashes, returns those whose Modrinth project says it can't run on a server
     * (client-only mods such as minimaps, shaders, HUDs). Unknown jars are kept.
     */
    suspend fun clientOnly(sha1s: Collection<String>): Set<String> {
        if (sha1s.isEmpty()) return emptySet()
        val body = buildJsonObject {
            putJsonArray("hashes") { sha1s.forEach { add(it) } }
            put("algorithm", "sha1")
        }
        val (code, text) = Http.postJson("$API/version_files", body.toString())
        if (code != 200) return emptySet()
        val byHash = Http.json.parseToJsonElement(text).jsonObject
            .mapValues { it.value.jsonObject["project_id"]!!.jsonPrimitive.content }
        if (byHash.isEmpty()) return emptySet()
        val clientOnlyProjects = byHash.values.distinct().chunked(100).flatMap { ids ->
            val q = enc(ids.joinToString(",", "[", "]") { "\"$it\"" })
            Http.getJson("$API/projects?ids=$q").jsonArray.map { it.jsonObject }
                .filter { it["server_side"]?.jsonPrimitive?.contentOrNull == "unsupported" }
                .map { it["id"]!!.jsonPrimitive.content }
        }.toSet()
        return byHash.filterValues { it in clientOnlyProjects }.keys
    }

    suspend fun version(versionId: String): ContentFile? = toFile(Http.getJson("$API/version/$versionId").jsonObject)

    private fun toFile(v: JsonObject): ContentFile? {
        val files = v["files"]!!.jsonArray.map { it.jsonObject }
        val f = files.firstOrNull { it["primary"]?.jsonPrimitive?.content == "true" } ?: files.firstOrNull() ?: return null
        val deps = v["dependencies"]?.jsonArray.orEmpty().map { it.jsonObject }
            .filter { it["dependency_type"]?.jsonPrimitive?.contentOrNull == "required" }
        return ContentFile(
            Source.MODRINTH,
            projectId = v["project_id"]!!.jsonPrimitive.content,
            fileId = v["id"]!!.jsonPrimitive.content,
            versionName = v["version_number"]?.jsonPrimitive?.contentOrNull ?: "",
            fileName = f["filename"]!!.jsonPrimitive.content,
            url = f["url"]!!.jsonPrimitive.content,
            hash = f["hashes"]?.jsonObject?.get("sha1")?.jsonPrimitive?.contentOrNull,
            hashAlgo = "SHA-1",
            requiredDeps = deps.map {
                DepRef(it["project_id"]?.jsonPrimitive?.contentOrNull, it["version_id"]?.jsonPrimitive?.contentOrNull)
            }.filter { it.projectId != null || it.versionId != null },
        )
    }
}

/** CurseForge Core API. The key is injected at build time (never committed). */
object CurseForge {
    private const val API = "https://api.curseforge.com/v1"
    private const val MINECRAFT = 432
    private const val CLASS_MODS = 6
    private const val CLASS_PLUGINS = 5
    private const val CLASS_MODPACKS = 4471
    val available: Boolean get() = BuildConfig.CURSEFORGE_API_KEY.isNotBlank()
    private val headers get() = mapOf("x-api-key" to BuildConfig.CURSEFORGE_API_KEY, "Accept" to "application/json")
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    suspend fun search(query: String, loader: Loader?, mc: String?, kind: ContentKind, modpack: Boolean = false, offset: Int = 0): List<ContentHit> {
        if (!available) return emptyList()
        val classId = when {
            modpack -> CLASS_MODPACKS
            kind == ContentKind.PLUGINS -> CLASS_PLUGINS
            else -> CLASS_MODS
        }
        val url = buildString {
            append("$API/mods/search?gameId=$MINECRAFT&classId=$classId&pageSize=30&index=$offset&sortField=2&sortOrder=desc")
            if (query.isNotBlank()) append("&searchFilter=${enc(query)}")
            if (mc != null) append("&gameVersion=${enc(mc)}")
            if (!modpack) loader?.curseLoaderType?.let { append("&modLoaderType=$it") }
        }
        return Http.getJson(url, headers).jsonObject["data"]!!.jsonArray.map { it.jsonObject }.map { m ->
            ContentHit(
                Source.CURSEFORGE,
                id = m["id"]!!.jsonPrimitive.content,
                slug = m["slug"]?.jsonPrimitive?.contentOrNull ?: "",
                title = m["name"]?.jsonPrimitive?.contentOrNull ?: "",
                description = m["summary"]?.jsonPrimitive?.contentOrNull ?: "",
                author = m["authors"]?.jsonArray?.firstOrNull()?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull ?: "",
                downloads = m["downloadCount"]?.jsonPrimitive?.longOrNull ?: 0,
                iconUrl = m["logo"]?.let { runCatching { it.jsonObject["thumbnailUrl"]?.jsonPrimitive?.contentOrNull }.getOrNull() },
            )
        }
    }

    suspend fun files(modId: String, loader: Loader?, mc: String?): List<ContentFile> {
        val url = buildString {
            append("$API/mods/$modId/files?pageSize=50")
            if (mc != null) append("&gameVersion=${enc(mc)}")
            loader?.curseLoaderType?.let { append("&modLoaderType=$it") }
        }
        return Http.getJson(url, headers).jsonObject["data"]!!.jsonArray.map { toFile(it.jsonObject) }
    }

    /** Batch lookup, used for CurseForge modpack manifests. */
    suspend fun filesById(ids: List<Long>): List<ContentFile> {
        if (ids.isEmpty()) return emptyList()
        val body = buildJsonObject { putJsonArray("fileIds") { ids.forEach { add(it) } } }
        val (code, text) = Http.postJson("$API/mods/files", body.toString(), headers)
        if (code !in 200..299) throw java.io.IOException("CurseForge HTTP $code")
        return Http.json.parseToJsonElement(text).jsonObject["data"]!!.jsonArray.map { toFile(it.jsonObject) }
    }

    private fun toFile(f: JsonObject): ContentFile {
        val id = f["id"]!!.jsonPrimitive.content
        val name = f["fileName"]!!.jsonPrimitive.content
        // Some authors disable 3rd-party distribution -> downloadUrl is null. The CDN path is predictable,
        // but we respect the author's choice and report it to the user instead.
        val url = f["downloadUrl"]?.jsonPrimitive?.contentOrNull
        val sha1 = f["hashes"]?.jsonArray?.map { it.jsonObject }
            ?.firstOrNull { it["algo"]?.jsonPrimitive?.intOrNull == 1 }?.get("value")?.jsonPrimitive?.contentOrNull
        return ContentFile(
            Source.CURSEFORGE,
            projectId = f["modId"]!!.jsonPrimitive.content,
            fileId = id,
            versionName = f["displayName"]?.jsonPrimitive?.contentOrNull ?: name,
            fileName = name,
            url = url,
            hash = sha1,
            hashAlgo = "SHA-1",
            // relationType 3 = RequiredDependency
            requiredDeps = f["dependencies"]?.jsonArray.orEmpty().map { it.jsonObject }
                .filter { it["relationType"]?.jsonPrimitive?.intOrNull == 3 }
                .mapNotNull { it["modId"]?.jsonPrimitive?.contentOrNull }.map { DepRef(it) },
        )
    }
}

private fun kotlinx.serialization.json.JsonArray?.orEmpty() = this ?: emptyList()
