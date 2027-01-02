package run.hexposure.place

import run.hexposure.core.Reply
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

/** What goes to a computer with a question. */
class Parcel(val type: String, val size: Long, val write: (OutputStream) -> Unit) {
    constructor(type: String, bytes: ByteArray) : this(type, bytes.size.toLong(), { it.write(bytes) })
}

/** The way to a computer. Tests can stand in for it. */
fun interface Door {
    /** `wait` is how long the computer may say nothing, in milliseconds. */
    fun ask(method: String, path: String, wait: Int, parcel: Parcel?): Reply
}

class WebDoor(private val address: String) : Door {
    override fun ask(method: String, path: String, wait: Int, parcel: Parcel?): Reply {
        val connection = URL(address + path).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 10_000
        connection.readTimeout = wait
        connection.useCaches = false
        // Only the app can send this. A web page that guesses the address can't, so it can't use the computer.
        connection.setRequestProperty("X-Hexposure", "1")
        connection.setRequestProperty("Accept-Encoding", "identity")
        if (parcel != null) {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", parcel.type)
            // The computer looks at the size before it takes anything.
            connection.setFixedLengthStreamingMode(parcel.size)
            try { connection.outputStream.use(parcel.write) } catch (e: Exception) { connection.disconnect(); throw e }
        }
        val code = connection.responseCode
        val body = (if (code >= 400) connection.errorStream else connection.inputStream) ?: ByteArrayInputStream(ByteArray(0))
        return Reply(code, mapOf("content-length" to connection.contentLengthLong.toString()), body, connection::disconnect) { if (code >= 400) connection.disconnect() }
    }

    companion object {
        const val PORT = 4390

        /** What people type or a link brings: with or without "https://", with or without the number at the end. */
        fun address(text: String): String {
            val plain = text.trim().trimEnd('/')
            if (plain.startsWith("http://", true)) throw IOException("The address has to begin with https.")
            val rest = plain.removePrefix("https://")
            if (!Regex("[A-Za-z0-9.-]+\\.[A-Za-z0-9-]+(:\\d{1,5})?").matches(rest)) throw IOException("This is not an address. It looks like name.something.ts.net:$PORT.")
            return "https://" + rest.lowercase() + if (':' in rest) "" else ":$PORT"
        }
    }
}
