package run.hexposure.core

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder

/** One small door to the network, so that tests can stand in for it. */
fun interface Http {
    fun get(url: String, headers: Map<String, String>): Reply
}

/** `abort` may come from another thread, and ends a read that is waiting for a silent server. */
class Reply(
    val code: Int, private val fields: Map<String, String>, val body: InputStream, val abort: () -> Unit = {}, private val end: () -> Unit = {},
) : Closeable {
    fun header(name: String): String? = fields[name.lowercase()]
    fun text(limit: Int = 32 * 1024 * 1024): String {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(32 * 1024)
        while (out.size() < limit) {
            val n = body.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toByteArray().decodeToString()
    }
    override fun close() {
        try { body.close() } catch (_: IOException) {}
        end()
    }
}

/** The user's own keys. Each one is sent to its own site only, never to the servers a download moves on to. */
class Keys(val huggingFace: String? = null, val civitai: String? = null) {
    fun headersFor(host: String): Map<String, String> {
        val key = when {
            host == "huggingface.co" -> huggingFace
            host == "civitai.com" || host == "civitai.red" -> civitai
            else -> null
        }
        return if (key.isNullOrBlank()) emptyMap() else mapOf("Authorization" to "Bearer ${key.trim()}")
    }
}

class SiteError(val code: Int, message: String) : IOException(message)

class WebHttp(private val keys: () -> Keys) : Http {
    override fun get(url: String, headers: Map<String, String>): Reply {
        var at = URI(url)
        repeat(8) {
            if (at.scheme != "https") throw IOException("Hexposure only uses safe connections (https).")
            val connection = at.toURL().openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 20_000
            connection.readTimeout = 40_000
            connection.setRequestProperty("User-Agent", "hexposure")
            connection.setRequestProperty("Accept-Encoding", "identity")
            keys().headersFor(at.host).forEach { (k, v) -> connection.setRequestProperty(k, v) }
            headers.forEach { (k, v) -> connection.setRequestProperty(k, v) }
            val code = connection.responseCode
            val next = connection.getHeaderField("Location")
            if (code in setOf(301, 302, 303, 307, 308) && next != null) {
                connection.disconnect()
                at = at.resolve(next)
                return@repeat
            }
            val fields = connection.headerFields.entries.mapNotNull { (k, v) -> k?.lowercase()?.let { it to v.joinToString(", ") } }.toMap()
            val body = (if (code >= 400) connection.errorStream else connection.inputStream) ?: java.io.ByteArrayInputStream(ByteArray(0))
            // A connection is closed only when something is left unread, so that the next request can use it again.
            return Reply(code, fields, body, abort = connection::disconnect) { if (code >= 400) connection.disconnect() }
        }
        throw IOException("The address keeps moving.")
    }
}

internal fun query(vararg pairs: Pair<String, String?>): String =
    pairs.filter { it.second != null }.joinToString("&") { (k, v) -> "$k=" + URLEncoder.encode(v, "UTF-8").replace("+", "%20") }

internal fun Http.json(url: String, site: Site): Pair<kotlinx.serialization.json.JsonElement, Reply> {
    get(url, mapOf("Accept" to "application/json")).use { reply ->
        if (reply.code != 200) throw SiteError(reply.code, site.explain(reply.code))
        return Catalogue.json.parseToJsonElement(reply.text()) to reply
    }
}
