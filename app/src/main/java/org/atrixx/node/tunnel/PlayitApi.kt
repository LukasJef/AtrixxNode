package org.atrixx.node.tunnel

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.addJsonObject
import org.atrixx.node.BuildConfig
import org.atrixx.node.core.Http
import java.io.IOException
import java.security.SecureRandom

/** Thrown when the API answered with status "fail"/"error"; [reason] is playit's error name. */
class PlayitException(val reason: String, message: String = "playit: $reason") : IOException(message)

data class PlayitTunnel(
    val id: String,
    val name: String,
    val address: String,
    val localPort: Int?,
    val tunnelType: String?,
    val status: String?,
)

/**
 * Minimal client for api.playit.gg, mirroring playit-agent's api_client crate (BSD-2-Clause).
 * Every call is POST <path> with a JSON body; responses are {"status":"success|fail|error","data":…}.
 */
class PlayitApi(private val secret: String? = null) {
    private val base = "https://api.playit.gg"

    private suspend fun call(path: String, body: JsonObject = JsonObject(emptyMap())): JsonElement {
        val headers = buildMap { if (secret != null) put("Authorization", "Agent-Key ${secret.trim()}") }
        val (code, text) = Http.postJson(base + path, body.toString(), headers)
        if (code == 429) throw PlayitException("TooManyRequests", "playit rate limit hit, try again in a minute")
        val obj = runCatching { Http.json.parseToJsonElement(text).jsonObject }
            .getOrElse { throw IOException("playit $path: HTTP $code, unreadable response") }
        return when (obj["status"]?.jsonPrimitive?.contentOrNull) {
            "success" -> obj["data"] ?: JsonNull
            "fail" -> throw PlayitException(obj["data"]?.let(::describe) ?: "fail")
            else -> throw PlayitException(obj["data"]?.let(::describe) ?: "error (HTTP $code)")
        }
    }

    private fun describe(e: JsonElement): String = when (e) {
        is JsonObject -> {
            val type = e["type"]?.jsonPrimitive?.contentOrNull
            val msg = e["message"]?.let { m -> (m as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull ?: m.toString() }
            listOfNotNull(type, msg).joinToString(": ").ifBlank { e.toString() }
        }
        else -> e.toString().trim('"')
    }

    // ---- Claim flow: link this phone to the user's own playit account ----

    /** Returns WaitingForUserVisit, WaitingForUser, UserAccepted or UserRejected. */
    suspend fun claimSetup(code: String): String = describe(
        call("/claim/setup", buildJsonObject {
            put("code", code)
            put("agent_type", "self-managed")
            put("version", "AtrixxNode ${BuildConfig.VERSION_NAME}")
        })
    )

    /** Returns the agent secret key once the user approved the claim in the browser. */
    suspend fun claimExchange(code: String): String =
        call("/claim/exchange", buildJsonObject { put("code", code) })
            .jsonObject["secret_key"]!!.jsonPrimitive.content

    // ---- Agent-authenticated calls ----

    suspend fun agentId(): String =
        call("/v1/agents/rundata").jsonObject["agent_id"]!!.jsonPrimitive.content

    /** Tunnels routed to this agent, including pending ones. */
    suspend fun tunnels(): List<PlayitTunnel> {
        val data = call("/v1/agents/rundata").jsonObject
        val active = data["tunnels"]?.jsonArray.orEmpty().map { it.jsonObject }.map { t ->
            val fields = t["agent_config"]?.jsonObject?.get("fields")?.jsonArray.orEmpty().map { it.jsonObject }
            PlayitTunnel(
                id = t["id"]!!.jsonPrimitive.content,
                name = t["name"]?.jsonPrimitive?.contentOrNull ?: "",
                address = t["display_address"]?.jsonPrimitive?.contentOrNull ?: "",
                localPort = fields.firstOrNull { it["name"]?.jsonPrimitive?.contentOrNull == "local_port" }
                    ?.get("value")?.jsonPrimitive?.contentOrNull?.toIntOrNull(),
                tunnelType = t["tunnel_type"]?.jsonPrimitive?.contentOrNull,
                status = t["disabled_reason"]?.jsonPrimitive?.contentOrNull,
            )
        }
        val pending = data["pending"]?.jsonArray.orEmpty().map { it.jsonObject }.map { t ->
            PlayitTunnel(
                id = t["id"]!!.jsonPrimitive.content,
                name = t["name"]?.jsonPrimitive?.contentOrNull ?: "",
                address = "",
                localPort = null,
                tunnelType = t["tunnel_type"]?.jsonPrimitive?.contentOrNull,
                status = t["status_msg"]?.jsonPrimitive?.contentOrNull ?: "pending",
            )
        }
        return active + pending
    }

    /** Creates a Minecraft Java tunnel pointing at 127.0.0.1:[localPort] on this agent. Returns the tunnel id. */
    suspend fun createMinecraftTunnel(agentId: String, name: String, localPort: Int): String {
        // Current v1 schema (as used by playit's own Minecraft plugin): "protocol" + "endpoint".
        val body = buildJsonObject {
            put("name", name.take(60))
            putJsonObject("protocol") {
                put("type", "tunnel-type")
                put("details", "minecraft-java")
            }
            putJsonObject("origin") {
                put("type", "agent")
                putJsonObject("data") {
                    put("agent_id", agentId)
                    putJsonObject("config") {
                        putJsonArray("fields") {
                            addJsonObject { put("name", "local_ip"); put("value", "127.0.0.1") }
                            addJsonObject { put("name", "local_port"); put("value", localPort.toString()) }
                        }
                    }
                }
            }
            putJsonObject("endpoint") {
                put("type", "region")
                putJsonObject("details") { put("region", "global") }
            }
            put("enabled", true)
        }
        return call("/v1/tunnels/create", body).jsonObject["id"]!!.jsonPrimitive.content
    }

    suspend fun deleteTunnel(id: String) {
        call("/tunnels/delete", buildJsonObject { put("tunnel_id", id) })
    }

    companion object {
        /** Errors that retrying won't fix. */
        val FATAL = setOf("RequiresVerifiedAccount", "RequiresPlayitPremium", "PublicPortRequiresPlayitPremium",
            "InvalidAgentId", "AgentNotFound", "AgentDisabledOverLimit", "InvalidTunnelConfig", "TunnelNameIsNotAscii", "TunnelNameTooLong")

        fun explain(reason: String): String = when (reason) {
            "AgentVersionTooOld" -> "the agent hasn't reported in yet, retrying"
            "RequiresVerifiedAccount" -> "verify your e-mail on playit.gg first (or use a full account instead of a guest one)"
            "RequiresPlayitPremium", "PublicPortRequiresPlayitPremium" -> "this needs playit Premium"
            "AgentNotFound", "InvalidAgentId" -> "playit doesn't know this agent, unlink and link the account again"
            "TooManyRequests" -> "rate limited by playit, retrying"
            "AgentDisabledOverLimit" -> "your playit account has too many agents. Delete old ones at playit.gg/account/agents"
            else -> reason
        }

        /** Same format as `playit claim generate`: 5 random bytes, hex. */
        fun newClaimCode(): String {
            val b = ByteArray(5).also { SecureRandom().nextBytes(it) }
            return b.joinToString("") { "%02x".format(it) }
        }
        fun claimUrl(code: String) = "https://playit.gg/claim/$code"
    }
}

private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()
