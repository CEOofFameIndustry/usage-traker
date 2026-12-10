package com.fameindustry.usagetracker.net

import com.fameindustry.usagetracker.R
import com.fameindustry.usagetracker.str
import android.util.Base64
import com.fameindustry.usagetracker.data.PairedPc
import com.fameindustry.usagetracker.data.Store
import com.fameindustry.usagetracker.data.TokenSummary
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.util.UUID
import java.util.zip.GZIPInputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Token counts from paired computers. The PC companion posts AES-256-GCM-sealed summaries to a random
 * ntfy.sh topic; the topic and key come from the pairing QR code, so the relay only sees ciphertext.
 */
object PcSync {
    private const val RELAY = "https://ntfy.sh"
    private val ID = Regex("[A-Za-z0-9]{1,32}")

    /** "ut1:<topic>:<key>" → a new pairing, or an error message. */
    fun parsePairing(code: String): Result<PairedPc> = runCatching {
        // The QR holds a link (any camera app can open it); a bare "ut1:…" code still works.
        val raw = code.trim().let {
            if (it.startsWith("usagetraker://", ignoreCase = true)) android.net.Uri.parse(it).getQueryParameter("code").orEmpty() else it
        }
        val parts = raw.split(":")
        require(parts.size == 3 && parts[0] == "ut1") { str(R.string.pc_err_not_code) }
        val (_, topic, key) = parts
        require(topic.matches(Regex("ut_[a-z0-9]{20}"))) { str(R.string.pc_err_bad_code) }
        require(runCatching { Base64.decode(key, Base64.URL_SAFE or Base64.NO_WRAP).size == 32 }.getOrDefault(false)) {
            str(R.string.pc_err_bad_key)
        }
        PairedPc(id = UUID.randomUUID().toString(), topic = topic, key = key)
    }

    fun add(pc: PairedPc): Boolean {
        if (Store.state.value.pcs.any { it.topic == pc.topic }) return false
        Store.update { it.copy(pcs = it.pcs + pc) }
        return true
    }

    fun remove(id: String) = Store.update { s -> s.copy(pcs = s.pcs.filterNot { it.id == id }) }

    suspend fun refreshAll() = coroutineScope {
        Store.state.value.pcs.map { async { refresh(it.id) } }.awaitAll()
    }

    suspend fun refresh(id: String) {
        val pc = Store.state.value.pcs.find { it.id == id } ?: return
        val updated = catching { fetchLatest(pc) }.getOrElse { e -> pc.copy(error = friendlyError(e)) }
        Store.update { s -> s.copy(pcs = s.pcs.map { if (it.id == id) updated else it }) }
    }

    /** Polls the topic for messages newer than the last one seen and keeps the newest that decrypts. */
    private suspend fun fetchLatest(pc: PairedPc): PairedPc {
        // The relay keeps messages ~12 h; the companion re-sends at least hourly, so there's always one.
        // The id comes from the relay: only ever put a plain token into the URL.
        val since = pc.lastMessageId?.takeIf { it.matches(ID) } ?: "12h"
        val text = http("$RELAY/${pc.topic}/json?poll=1&since=$since")
        var result = pc.copy(error = null)
        for (line in text.lineSequence().filter { it.isNotBlank() }) {
            val msg = runCatching { json.parseToJsonElement(line) }.getOrNull() ?: continue
            if (msg.at("event").str() != "message") continue
            // Bodies over 4 KB are turned into attachments by the relay.
            // Only follow attachment links back to the relay itself, never to a URL the message names elsewhere.
            val attachment = msg.at("attachment", "url").str()
            if (attachment != null && !attachment.startsWith("$RELAY/file/")) continue
            val body = attachment?.let { http(it) } ?: msg.at("message").str() ?: continue
            val summary = runCatching { open(body, pc.key) }.getOrNull() ?: continue // not ours / tampered
            if (summary.at >= (result.summary?.at ?: 0)) {
                result = result.copy(summary = summary, lastMessageId = msg.at("id").str()?.takeIf { it.matches(ID) } ?: result.lastMessageId)
            }
        }
        if (result.summary == null) result = result.copy(error = str(R.string.pc_no_data))
        return result
    }

    /** base64(nonce 12 | ciphertext | tag 16) → gunzip → JSON. GCM rejects anything not sealed with our key. */
    private fun open(body: String, keyB64: String): TokenSummary {
        val raw = Base64.decode(body.trim(), Base64.DEFAULT)
        val key = SecretKeySpec(Base64.decode(keyB64, Base64.URL_SAFE or Base64.NO_WRAP), "AES")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, raw, 0, 12))
        val plain = cipher.doFinal(raw, 12, raw.size - 12)
        val jsonText = GZIPInputStream(plain.inputStream()).bufferedReader().use { it.readText() }
        return json.decodeFromString(TokenSummary.serializer(), jsonText)
    }
}
