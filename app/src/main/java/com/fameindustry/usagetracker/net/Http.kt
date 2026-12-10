package com.fameindustry.usagetracker.net

import com.fameindustry.usagetracker.R
import com.fameindustry.usagetracker.str
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.URL
import java.net.URLEncoder
import java.time.Instant

class HttpException(val code: Int, val body: String, val retryAfterSec: Long? = null) :
    Exception("HTTP $code: ${body.take(300)}")

val json = Json { ignoreUnknownKeys = true; isLenient = true }

/** Plain HttpURLConnection: no extra deps, enough for a handful of JSON calls. */
suspend fun http(
    url: String,
    method: String = "GET",
    headers: Map<String, String> = emptyMap(),
    body: String? = null,
    contentType: String = "application/json",
): String {
    // Network errors (DNS, connect) are often momentary: the radio waking up, or the app having
    // just come back to the foreground. Retry those; HTTP error codes are final.
    var attempt = 0
    while (true) {
        try {
            return httpOnce(url, method, headers, body, contentType)
        } catch (e: IOException) {
            if (++attempt >= 3) throw e
            delay(1500L * attempt)
        }
    }
}

private suspend fun httpOnce(
    url: String,
    method: String,
    headers: Map<String, String>,
    body: String?,
    contentType: String,
): String = withContext(Dispatchers.IO) {
    val conn = URL(url).openConnection() as HttpURLConnection
    try {
        conn.requestMethod = method
        conn.connectTimeout = 20_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("Accept", "application/json")
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", contentType)
            conn.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.use { readCapped(it) } ?: ""
        if (code !in 200..299) throw HttpException(code, text, conn.getHeaderField("Retry-After")?.toLongOrNull())
        text
    } finally {
        conn.disconnect()
    }
}

/** Every response here is small JSON; a cap keeps a hostile or broken server from filling memory. */
private const val MAX_BODY = 8 * 1024 * 1024

private fun readCapped(input: java.io.InputStream): String {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        out.write(buf, 0, n)
        if (out.size() > MAX_BODY) throw IOException("Response too large")
    }
    return out.toString("UTF-8")
}

/** Lives as long as the process: for work that must outlive the screen that started it. */
val AppScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

/** Like runCatching, but a cancelled coroutine stays cancelled instead of becoming an "error". */
suspend fun <T> catching(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}

/** The provider's own error text, if the body is the usual JSON error shape. */
private fun serverMessage(e: HttpException): String? = runCatching {
    val o = json.parseToJsonElement(e.body)
    o.at("error", "message").str() ?: o.at("error_description").str() ?: o.at("error").str() ?: o.at("detail").str()
}.getOrNull()?.take(160)

/** Short, human message for the UI instead of a raw response body. */
fun friendlyError(e: Throwable): String = when (e) {
    is HttpException -> when (e.code) {
        429 -> str(R.string.err_429)
        401 -> str(R.string.err_401)
        // A refresh token the provider no longer accepts (revoked, expired or already used): sign in again.
        400 -> if (Regex("invalid_grant|refresh.?token", RegexOption.IGNORE_CASE).containsMatchIn(e.body)) str(R.string.err_401)
            else str(R.string.err_http, e.code) + (serverMessage(e)?.let { ": $it" } ?: "")
        403 -> str(R.string.err_403) + (serverMessage(e)?.let { ": $it" } ?: str(R.string.err_403_hint))
        in 500..599 -> str(R.string.err_5xx, e.code)
        else -> str(R.string.err_http, e.code) + (serverMessage(e)?.let { ": $it" } ?: "")
    }
    is UnknownHostException, is ConnectException, is SocketTimeoutException -> str(R.string.err_offline)
    else -> e.message?.take(160) ?: e.toString()
}

suspend fun httpJson(
    url: String,
    method: String = "GET",
    headers: Map<String, String> = emptyMap(),
    body: String? = null,
    contentType: String = "application/json",
): JsonObject = json.parseToJsonElement(http(url, method, headers, body, contentType)).jsonObject

fun form(vararg pairs: Pair<String, String>): String =
    pairs.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }

fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

// Small helpers for walking loosely-typed JSON.
fun JsonElement?.obj(): JsonObject? = this as? JsonObject
fun JsonElement?.at(vararg keys: String): JsonElement? {
    var cur: JsonElement? = this
    for (k in keys) cur = (cur as? JsonObject)?.get(k)
    return cur
}
fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it.isString || it.content != "null" }?.content
fun JsonElement?.num(): Double? = (this as? JsonPrimitive)?.let { it.doubleOrNull ?: it.content.toDoubleOrNull() }
fun JsonElement?.long(): Long? = (this as? JsonPrimitive)?.longOrNull
fun JsonElement?.bool(): Boolean? = (this as? JsonPrimitive)?.booleanOrNull

/** ISO-8601 string or epoch seconds/millis to epoch millis. */
fun JsonElement?.timeMillis(): Long? {
    val p = this as? JsonPrimitive ?: return null
    p.longOrNull?.let { return if (it < 10_000_000_000L) it * 1000 else it }
    p.doubleOrNull?.let { return (if (it < 1e10) it * 1000 else it).toLong() }
    return runCatching { Instant.parse(p.content).toEpochMilli() }.getOrNull()
}
