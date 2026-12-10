package com.fameindustry.usagetracker.net

import com.fameindustry.usagetracker.R
import com.fameindustry.usagetracker.str
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom

class Pkce {
    val verifier: String = randomToken(48)
    val challenge: String = b64url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
    val state: String = randomToken(24)
}

fun randomToken(bytes: Int): String = ByteArray(bytes).also { SecureRandom().nextBytes(it) }.let(::b64url)

private fun b64url(b: ByteArray) = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

/** Payload of a JWT, without verifying it (we only read our own id_token's claims). */
fun jwtClaims(token: String): JsonObject? = runCatching {
    val part = token.split(".")[1]
    json.parseToJsonElement(String(Base64.decode(part, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP))).jsonObject
}.getOrNull()

/**
 * One-shot HTTP server on the loopback interface. The phone's browser is sent back to
 * http://localhost:<port>/... after login, which lands here with ?code=...&state=...
 */
class LoopbackServer(port: Int = 0) : AutoCloseable {
    private val socket = ServerSocket(port, 1, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = socket.localPort

    /** Waits for the redirect and returns its query parameters. */
    suspend fun awaitRedirect(timeoutMs: Long = 5 * 60_000): Map<String, String> = withContext(Dispatchers.IO) {
        // Short accept timeout so a cancelled coroutine (user pressed "Скасувати") stops promptly.
        socket.soTimeout = 1000
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            ensureActive()
            if (System.currentTimeMillis() > deadline) throw Exception(str(R.string.err_login_timeout))
            val client = try {
                socket.accept()
            } catch (e: SocketTimeoutException) {
                continue
            }
            client.use { c ->
                val line = c.getInputStream().bufferedReader().readLine() ?: return@use
                val path = line.split(" ").getOrNull(1) ?: return@use
                val uri = Uri.parse("http://localhost$path")
                val params = uri.queryParameterNames.associateWith { uri.getQueryParameter(it) ?: "" }
                val ok = "code" in params || "error" in params
                val html = if (ok) {
                    "<h2>${str(R.string.oauth_done)}</h2><p><a href='usagetraker://done' style='font-size:20px'>${str(R.string.oauth_back)}</a></p>" +
                        "<script>location.href='usagetraker://done'</script>"
                } else "Not found"
                val body = ("<html><meta charset='utf-8'><meta name='viewport' content='width=device-width'>" +
                    "<body style='font-family:sans-serif;padding:32px'>$html</body></html>").toByteArray()
                c.getOutputStream().apply {
                    write(("HTTP/1.1 ${if (ok) "200 OK" else "404 Not Found"}\r\nContent-Type: text/html; charset=utf-8\r\n" +
                        "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray())
                    write(body)
                    flush()
                }
                if (ok) return@withContext params
            }
        }
        @Suppress("UNREACHABLE_CODE")
        emptyMap()
    }

    override fun close() = socket.close()
}
