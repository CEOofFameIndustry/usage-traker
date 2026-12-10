package com.fameindustry.usagetracker.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import java.io.File

/** Whole app state in one JSON file in private storage. Small enough to rewrite on every change. */
object Store {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private lateinit var file: File
    private val _state = MutableStateFlow(AppState())
    val state: StateFlow<AppState> = _state

    private const val MAX_LOGS = 1000
    private const val USAGE_DAYS = 60

    fun init(context: Context) {
        if (::file.isInitialized) return
        file = File(context.filesDir, "state.json")
        _state.value = runCatching {
            val raw = file.readBytes()
            val text = if (Vault.isSealed(raw)) Vault.open(raw).decodeToString() else raw.decodeToString()
            json.decodeFromString<AppState>(text)
        }.getOrDefault(AppState())
        // A file from before encryption: seal it right away.
        if (file.exists() && runCatching { !Vault.isSealed(file.readBytes()) }.getOrDefault(false)) write(_state.value)
    }

    @Synchronized
    fun update(transform: (AppState) -> AppState) {
        val next = transform(_state.value).let { s ->
            val today = System.currentTimeMillis() / 86_400_000L
            s.copy(
                logs = s.logs.takeLast(MAX_LOGS),
                usage = s.usage.filter { it.day > today - USAGE_DAYS },
            )
        }
        _state.value = next
        write(next)
    }

    private fun write(state: AppState) {
        val plain = json.encodeToString(AppState.serializer(), state).encodeToByteArray()
        // If the Keystore is broken on some device, keep working with the private (sandboxed) file.
        val bytes = runCatching { Vault.seal(plain) }.getOrDefault(plain)
        val tmp = File(file.parentFile, "state.json.tmp")
        tmp.writeBytes(bytes)
        tmp.renameTo(file)
    }

    fun account(id: String): Account? = _state.value.accounts.find { it.id == id }

    fun updateAccount(id: String, transform: (Account) -> Account) = update { s ->
        s.copy(accounts = s.accounts.map { if (it.id == id) transform(it) else it })
    }

    fun log(type: LogType, account: Account, text: String, device: String? = null) = update { s ->
        s.copy(logs = s.logs + LogEntry(System.currentTimeMillis(), type, account.id, account.name, text, device))
    }
}
