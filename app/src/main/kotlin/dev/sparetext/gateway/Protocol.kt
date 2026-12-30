package dev.sparetext.gateway

import java.net.URI
import java.net.URLDecoder
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The whole language this app speaks with a server. docs/protocol.md explains it in words. */
val wire = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

@Serializable
data class Capabilities(val send: Boolean = true, val receive: Boolean = true, val deliveryReports: Boolean = true)

@Serializable
data class PairRequest(
    val code: String,
    val name: String,
    val model: String,
    val os: String,
    val appVersion: String,
    val platform: String = "android",
    val mode: String = "native",
    val capabilities: Capabilities = Capabilities(),
)

@Serializable
data class Wake(val type: String = "", val url: String = "")

@Serializable
data class Config(
    val pollSeconds: Int = 60,
    val sendIntervalMs: Long = 1500,
    val maxBatch: Int = 10,
    val receiveEnabled: Boolean = true,
)

@Serializable
data class Device(val id: String = "", val name: String = "", val enabled: Boolean = true)

@Serializable
data class PairResponse(val device: Device, val token: String, val wake: Wake? = null, val config: Config = Config())

/** A text the server wants sent. */
@Serializable
data class Job(
    val id: String,
    val to: String,
    val text: String = "",
    val expiresAt: String? = null,
    /** 1 for a new text and for one a person chose to send again. Higher when the server only repeats itself. */
    val attempt: Int = 1,
    val subscriptionId: Int? = null,
)

/** What happened to a text: sent, delivered or failed. */
@Serializable
data class Result(val id: String, val status: String, val at: String, val error: String? = null)

/** A text this phone received. [localId] never repeats, so the server can drop a copy. */
@Serializable
data class Received(val localId: String, val from: String, val text: String, val receivedAt: String)

@Serializable
data class Status(
    val battery: Double? = null,
    val charging: Boolean? = null,
    val appState: String = "background",
    val wakeConnected: Boolean = false,
    val smsAllowed: Boolean = true,
    val appVersion: String,
    val mode: String = "native",
)

@Serializable
data class SyncRequest(
    val status: Status,
    val results: List<Result> = emptyList(),
    val received: List<Received> = emptyList(),
    val want: Int = 0,
)

@Serializable
data class SyncResponse(
    val jobs: List<Job> = emptyList(),
    val config: Config = Config(),
    val device: Device = Device(),
    val updateRequired: Boolean = false,
    val wake: Wake? = null,
)

@Serializable
data class ErrorBody(val error: ErrorDetail? = null)

@Serializable
data class ErrorDetail(val code: String = "", val message: String = "")

/** What the QR code holds. */
data class PairLink(val server: String, val code: String)

object Pairing {
    /** Reads sparetext://pair?server=https%3A%2F%2Fexample.com&code=K7Q4M2, or null when it isn't one. */
    fun parse(link: String): PairLink? {
        val uri = runCatching { URI(link) }.getOrNull() ?: return null
        if (uri.scheme != "sparetext" || uri.host != "pair") return null
        val query = uri.rawQuery.orEmpty().split('&').associate {
            it.substringBefore('=') to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
        }
        val server = cleanServer(query["server"].orEmpty()) ?: return null
        val code = query["code"].orEmpty().trim().uppercase()
        return if (code.isEmpty()) null else PairLink(server, code)
    }

    /** An address as people type it, turned into an origin. Plain http is for a server on this machine only. */
    fun cleanServer(typed: String): String? {
        val t = typed.trim().trimEnd('/')
        if (t.isEmpty()) return null
        val uri = runCatching { URI(if ("://" in t) t else "https://$t") }.getOrNull() ?: return null
        val host = uri.host ?: return null
        val local = host == "localhost" || host == "127.0.0.1" || host == "10.0.2.2"
        if (uri.scheme != "https" && !(uri.scheme == "http" && local)) return null
        return uri.scheme + "://" + host + if (uri.port > 0) ":${uri.port}" else ""
    }
}
