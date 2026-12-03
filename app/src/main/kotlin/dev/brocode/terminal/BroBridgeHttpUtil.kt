package dev.brocode.terminal

import org.json.JSONObject
import java.io.OutputStream
import java.net.URLDecoder

/**
 * Shared HTTP response formatting and query-string parsing helpers for the local Android bridge.
 */
object BroBridgeHttpUtil {
    fun parseQueryParams(rawTarget: String): Map<String, String> {
        val q = rawTarget.substringAfter("?", "")
        if (q.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (pair in q.split("&")) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val k = if (eq >= 0) pair.substring(0, eq) else pair
            val v = if (eq >= 0) pair.substring(eq + 1) else ""
            try {
                result[URLDecoder.decode(k, "UTF-8")] = URLDecoder.decode(v, "UTF-8")
            } catch (_: Exception) {
                result[k] = v
            }
        }
        return result
    }

    fun sendPlainText(out: OutputStream, status: Int, text: String) {
        try {
            val bytes = text.toByteArray(Charsets.UTF_8)
            val headers = buildString {
                append("HTTP/1.1 $status OK\r\n")
                append("Content-Type: text/plain; charset=utf-8\r\n")
                append("Content-Length: ${bytes.size}\r\n")
                append("Connection: close\r\n")
                append("\r\n")
            }.toByteArray(Charsets.UTF_8)
            out.write(headers)
            out.write(bytes)
            out.flush()
        } catch (_: Exception) {}
    }

    fun sendJson(out: OutputStream, status: Int, payload: JSONObject) {
        try {
            val statusText = when (status) {
                200 -> "OK"
                400 -> "Bad Request"
                403 -> "Forbidden"
                404 -> "Not Found"
                503 -> "Service Unavailable"
                else -> "Internal Server Error"
            }
            val bytes = (payload.toString() + "\n").toByteArray(Charsets.UTF_8)
            val headers = buildString {
                append("HTTP/1.1 $status $statusText\r\n")
                append("Content-Type: application/json; charset=utf-8\r\n")
                append("Content-Length: ${bytes.size}\r\n")
                append("Connection: close\r\n")
                append("\r\n")
            }.toByteArray(Charsets.UTF_8)
            out.write(headers)
            out.write(bytes)
            out.flush()
        } catch (_: Exception) {}
    }
}
